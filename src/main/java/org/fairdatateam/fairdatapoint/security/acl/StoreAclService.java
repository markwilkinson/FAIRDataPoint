/**
 * The MIT License
 * Copyright © 2017 FAIR Data Team
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 * THE SOFTWARE.
 */
package org.fairdatateam.fairdatapoint.security.acl;

import lombok.extern.slf4j.Slf4j;
import org.fairdatateam.fairdatapoint.user.UserRole;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.acls.jdbc.JdbcMutableAclService;
import org.springframework.security.acls.jdbc.LookupStrategy;
import org.springframework.security.acls.domain.PrincipalSid;
import org.springframework.security.acls.model.AclCache;
import org.springframework.security.acls.model.MutableAcl;
import org.springframework.security.acls.model.NotFoundException;
import org.springframework.security.acls.model.ObjectIdentity;
import org.springframework.security.acls.model.Permission;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.util.List;
import java.util.function.Supplier;

import static java.lang.String.format;

/**
 * Spring Security's standard JDBC ACL service on the application store's Virtuoso (Mongo-free FDP).
 *
 * <p>Each change runs in its own transaction, as JdbcMutableAclService requires (the FDP has no transactional
 * services). The first concurrent grants for a new user race on inserting the user's SID row; Virtuoso then kills
 * the whole transaction, so a change that fails on a uniqueness violation is retried once.</p>
 */
@Slf4j
public class StoreAclService extends JdbcMutableAclService {

    /** Virtuoso's last IDENTITY value inserted on this connection. */
    private static final String IDENTITY_QUERY = "SELECT identity_value()";

    private static final String DELETE_ENTRIES_OF_SID =
            "DELETE FROM acl_entry WHERE sid IN (SELECT id FROM acl_sid WHERE sid = ? AND principal = 1)";

    private final TransactionTemplate transactions;

    private final JdbcTemplate jdbc;

    private final AclCache cache;

    public StoreAclService(DataSource dataSource, PlatformTransactionManager transactionManager,
                           LookupStrategy lookupStrategy, AclCache aclCache) {
        super(dataSource, lookupStrategy, aclCache);
        this.transactions = new TransactionTemplate(transactionManager);
        this.jdbc = new JdbcTemplate(dataSource);
        this.cache = aclCache;
        setAclClassIdSupported(true);
        setClassIdentityQuery(IDENTITY_QUERY);
        setSidIdentityQuery(IDENTITY_QUERY);
    }

    private <T> T inTransaction(Supplier<T> change) {
        try {
            return transactions.execute(status -> change.get());
        }
        catch (DataIntegrityViolationException exception) {
            log.info("Retrying an ACL change after a concurrent insert: {}", exception.getMessage());
            return transactions.execute(status -> change.get());
        }
    }

    @Override
    public MutableAcl createAcl(ObjectIdentity objectIdentity) {
        return inTransaction(() -> super.createAcl(objectIdentity));
    }

    @Override
    public MutableAcl updateAcl(MutableAcl acl) {
        return inTransaction(() -> super.updateAcl(acl));
    }

    @Override
    public void deleteAcl(ObjectIdentity objectIdentity, boolean deleteChildren) {
        inTransaction(() -> {
            super.deleteAcl(objectIdentity, deleteChildren);
            return null;
        });
    }

    /**
     * Makes a user the owner of an object, with the given permissions, as the system rather than as a logged-in
     * caller: factory defaults are written at first start, before anyone can log in. Permissions the user already
     * has are not added twice. Spring's ACL code checks the
     * current authentication, so this runs briefly as that user with the admin role.
     */
    public void grantAsOwner(ObjectIdentity identity, String userUuid, List<Permission> permissions) {
        final SecurityContext previous = SecurityContextHolder.getContext();
        final SecurityContext system = SecurityContextHolder.createEmptyContext();
        system.setAuthentication(new UsernamePasswordAuthenticationToken(userUuid, null,
                List.of(new SimpleGrantedAuthority(format("ROLE_%s", UserRole.ADMIN.name())))));
        SecurityContextHolder.setContext(system);
        try {
            MutableAcl acl;
            try {
                acl = (MutableAcl) readAclById(identity);
            }
            catch (NotFoundException exception) {
                acl = createAcl(identity);
            }
            acl.setOwner(new PrincipalSid(userUuid));
            final PrincipalSid sid = new PrincipalSid(userUuid);
            for (Permission permission : permissions) {
                final boolean granted = acl.getEntries().stream().anyMatch(entry -> {
                    return entry.getSid().equals(sid) && entry.getPermission().getMask() == permission.getMask();
                });
                if (!granted) {
                    acl.insertAce(acl.getEntries().size(), permission, sid, true);
                }
            }
            updateAcl(acl);
        }
        finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    /** Removes every permission granted to a user, on any object (the user is being deleted). */
    public void deleteEntriesOf(String userUuid) {
        inTransaction(() -> jdbc.update(DELETE_ENTRIES_OF_SID, userUuid));
        cache.clearCache();
    }

    /** Removes all ACLs (factory reset, development data). */
    public void deleteAll() {
        inTransaction(() -> {
            jdbc.update("DELETE FROM acl_entry");
            jdbc.update("DELETE FROM acl_object_identity");
            return null;
        });
        cache.clearCache();
    }
}
