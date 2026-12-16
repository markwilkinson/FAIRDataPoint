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

import org.fairdatateam.fairdatapoint.rdf.metadata.Metadata;
import org.fairdatateam.fairdatapoint.user.UserRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.cache.concurrent.ConcurrentMapCache;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.acls.domain.AclAuthorizationStrategyImpl;
import org.springframework.security.acls.domain.BasePermission;
import org.springframework.security.acls.domain.ConsoleAuditLogger;
import org.springframework.security.acls.domain.DefaultPermissionGrantingStrategy;
import org.springframework.security.acls.domain.ObjectIdentityImpl;
import org.springframework.security.acls.domain.PrincipalSid;
import org.springframework.security.acls.domain.SpringCacheBasedAclCache;
import org.springframework.security.acls.jdbc.BasicLookupStrategy;
import org.springframework.security.acls.jdbc.JdbcMutableAclService;
import org.springframework.security.acls.model.Acl;
import org.springframework.security.acls.model.MutableAcl;
import org.springframework.security.acls.model.NotFoundException;
import org.springframework.security.acls.model.ObjectIdentity;
import org.springframework.security.acls.model.Permission;
import org.springframework.security.acls.model.Sid;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static java.lang.String.format;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Spike B (Mongo-free FDP): Spring Security's standard JDBC ACL service on Virtuoso SQL, used the way
 * MemberService and the permission evaluator use the Mongo ACL service today. Runs only against a live Virtuoso:
 * set SPIKE_VIRTUOSO_JDBC (e.g. jdbc:virtuoso://localhost:1111) and SPIKE_VIRTUOSO_PASSWORD (user dba).
 */
@EnabledIfEnvironmentVariable(named = "SPIKE_VIRTUOSO_JDBC", matches = ".+")
public class AclOnVirtuosoSpikeTest {

    private static final String BASE = "https://fdp.example.org/";

    private static final String ALBERT = "7e64818d-6276-46fb-8bb1-732e6e09f7e9";

    private static final String NIKOLA = "b5b92c69-5ed9-4054-954d-0121c29b6800";

    private static final String ADMIN_ROLE = format("ROLE_%s", UserRole.ADMIN.name());

    /** Spring's ACL schema with string object ids (class_id_type), long enough for metadata URIs. */
    private static final List<String> SCHEMA = List.of(
            "CREATE TABLE acl_sid (id BIGINT IDENTITY, principal SMALLINT NOT NULL, sid VARCHAR(100) NOT NULL,"
                    + " PRIMARY KEY (id))",
            "CREATE UNIQUE INDEX acl_sid_uk ON acl_sid (sid, principal)",
            "CREATE TABLE acl_class (id BIGINT IDENTITY, class VARCHAR(255) NOT NULL, class_id_type VARCHAR(100),"
                    + " PRIMARY KEY (id))",
            "CREATE UNIQUE INDEX acl_class_uk ON acl_class (class)",
            "CREATE TABLE acl_object_identity (id BIGINT IDENTITY, object_id_class BIGINT NOT NULL,"
                    + " object_id_identity VARCHAR(1000) NOT NULL, parent_object BIGINT, owner_sid BIGINT,"
                    + " entries_inheriting SMALLINT NOT NULL, PRIMARY KEY (id),"
                    + " FOREIGN KEY (parent_object) REFERENCES acl_object_identity (id),"
                    + " FOREIGN KEY (object_id_class) REFERENCES acl_class (id),"
                    + " FOREIGN KEY (owner_sid) REFERENCES acl_sid (id))",
            "CREATE UNIQUE INDEX acl_object_identity_uk ON acl_object_identity (object_id_class, object_id_identity)",
            "CREATE TABLE acl_entry (id BIGINT IDENTITY, acl_object_identity BIGINT NOT NULL,"
                    + " ace_order INTEGER NOT NULL, sid BIGINT NOT NULL, mask INTEGER NOT NULL,"
                    + " granting SMALLINT NOT NULL, audit_success SMALLINT NOT NULL,"
                    + " audit_failure SMALLINT NOT NULL, PRIMARY KEY (id),"
                    + " FOREIGN KEY (acl_object_identity) REFERENCES acl_object_identity (id),"
                    + " FOREIGN KEY (sid) REFERENCES acl_sid (id))",
            "CREATE UNIQUE INDEX acl_entry_uk ON acl_entry (acl_object_identity, ace_order)"
    );

    private final ConcurrentMapCache cache = new ConcurrentMapCache("ACL_CACHE");

    private DriverManagerDataSource dataSource;

    private JdbcMutableAclService aclService;

    private TransactionTemplate transactions;

    @BeforeEach
    public void setUp() {
        dataSource = new DriverManagerDataSource(
                System.getenv("SPIKE_VIRTUOSO_JDBC"), "dba", System.getenv("SPIKE_VIRTUOSO_PASSWORD"));
        final JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        for (String table : List.of("acl_entry", "acl_object_identity", "acl_class", "acl_sid")) {
            try {
                jdbc.execute("DROP TABLE " + table);
            }
            catch (DataAccessException exception) {
                // not there yet
            }
        }
        SCHEMA.forEach(jdbc::execute);

        final AclAuthorizationStrategyImpl authorization =
                new AclAuthorizationStrategyImpl(new SimpleGrantedAuthority(ADMIN_ROLE));
        final DefaultPermissionGrantingStrategy granting =
                new DefaultPermissionGrantingStrategy(new ConsoleAuditLogger());
        final SpringCacheBasedAclCache aclCache = new SpringCacheBasedAclCache(cache, granting, authorization);
        final BasicLookupStrategy lookup = new BasicLookupStrategy(dataSource, aclCache, authorization, granting);
        lookup.setAclClassIdSupported(true);
        aclService = new JdbcMutableAclService(dataSource, lookup, aclCache);
        aclService.setAclClassIdSupported(true);
        aclService.setClassIdentityQuery("SELECT identity_value()");
        aclService.setSidIdentityQuery("SELECT identity_value()");
        transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        authenticate();
    }

    private static void authenticate() {
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken(ALBERT, null, List.of(new SimpleGrantedAuthority(ADMIN_ROLE))));
    }

    private static ObjectIdentity metadata(String path) {
        return new ObjectIdentityImpl(Metadata.class, BASE + path);
    }

    /** As MemberService.retrieveAcl: read, or create when there is none. */
    private MutableAcl retrieveAcl(ObjectIdentity identity) {
        try {
            return (MutableAcl) aclService.readAclById(identity);
        }
        catch (NotFoundException exception) {
            return aclService.createAcl(identity);
        }
    }

    /** As MemberService.createPermission / insertAce. */
    private void grant(ObjectIdentity identity, String userUuid, Permission... permissions) {
        transactions.executeWithoutResult(status -> {
            final MutableAcl acl = retrieveAcl(identity);
            for (Permission permission : permissions) {
                acl.insertAce(acl.getEntries().size(), permission, new PrincipalSid(userUuid), true);
            }
            aclService.updateAcl(acl);
        });
    }

    private boolean isGranted(ObjectIdentity identity, String userUuid, Permission permission) {
        cache.clear();
        final Acl acl = aclService.readAclById(identity);
        final List<Sid> sids = List.of(new PrincipalSid(userUuid));
        try {
            return acl.isGranted(List.of(permission), sids, false);
        }
        catch (NotFoundException exception) {
            return false;
        }
    }

    @Test
    public void ownerAndMembersAsMemberServiceDoesIt() {
        final ObjectIdentity catalog = metadata("catalog/3f1d2c9e-2a4b-4c55-9d7e-0b8a1c2d3e4f");
        final ObjectIdentity dataset = metadata("dataset/" + "x".repeat(400));

        grant(catalog, ALBERT, BasePermission.WRITE, BasePermission.CREATE, BasePermission.DELETE,
                BasePermission.ADMINISTRATION);
        grant(catalog, NIKOLA, BasePermission.WRITE, BasePermission.CREATE);
        grant(dataset, ALBERT, BasePermission.WRITE);

        assertThat(isGranted(catalog, ALBERT, BasePermission.ADMINISTRATION)).isTrue();
        assertThat(isGranted(catalog, NIKOLA, BasePermission.CREATE)).isTrue();
        assertThat(isGranted(catalog, NIKOLA, BasePermission.DELETE)).isFalse();
        assertThat(isGranted(dataset, NIKOLA, BasePermission.WRITE)).isFalse();

        // batch read, as AclPermissionCacheOptimizer does
        cache.clear();
        final Map<ObjectIdentity, Acl> both = aclService.readAclsById(List.of(catalog, dataset));
        assertThat(both).containsOnlyKeys(catalog, dataset);
        assertThat(both.get(catalog).getEntries()).hasSize(6);
        assertThat(both.get(catalog).getObjectIdentity().getIdentifier()).isEqualTo(catalog.getIdentifier());

        // as MemberService.deleteMember: remove one user's entries, highest index first
        transactions.executeWithoutResult(status -> {
            final MutableAcl acl = (MutableAcl) aclService.readAclById(catalog);
            for (int index = acl.getEntries().size() - 1; index >= 0; index--) {
                if (acl.getEntries().get(index).getSid().equals(new PrincipalSid(NIKOLA))) {
                    acl.deleteAce(index);
                }
            }
            aclService.updateAcl(acl);
        });
        assertThat(isGranted(catalog, NIKOLA, BasePermission.WRITE)).isFalse();
        assertThat(isGranted(catalog, ALBERT, BasePermission.WRITE)).isTrue();

        transactions.executeWithoutResult(status -> aclService.deleteAcl(dataset, true));
        cache.clear();
        assertThatThrownBy(() -> aclService.readAclById(dataset)).isInstanceOf(NotFoundException.class);
    }

    @Test
    public void concurrentWriters() throws Exception {
        final int threads = 8;
        final int perThread = 10;
        // the user's SID and the Metadata class already exist, as for any user who already owns something; the
        // very first concurrent grants for a new user race on inserting its SID (Spring's behaviour on any DB)
        grant(metadata("catalog/warm-up"), ALBERT, BasePermission.WRITE);
        final ExecutorService pool = Executors.newFixedThreadPool(threads);
        final List<Future<Integer>> results = new ArrayList<>();
        for (int thread = 0; thread < threads; thread++) {
            final int number = thread;
            results.add(pool.submit(() -> {
                authenticate();
                int failures = 0;
                for (int item = 0; item < perThread; item++) {
                    try {
                        grant(metadata(format("dataset/t%d-%d", number, item)), ALBERT, BasePermission.WRITE);
                    }
                    catch (DataAccessException exception) {
                        failures++;
                        System.out.println("concurrent write failed: " + exception.getClass().getName() + ": "
                                + exception.getMessage());
                    }
                }
                return failures;
            }));
        }
        int failures = 0;
        for (Future<Integer> result : results) {
            failures += result.get();
        }
        pool.shutdown();
        pool.awaitTermination(1, TimeUnit.MINUTES);
        System.out.println(format("concurrent writers: %d of %d grants failed", failures, threads * perThread));
        final Long stored = new JdbcTemplate(dataSource)
                .queryForObject("SELECT COUNT(*) FROM acl_object_identity", Long.class);
        assertThat(stored + failures).isEqualTo(threads * perThread + 1);
        assertThat(failures).isZero();
    }
}
