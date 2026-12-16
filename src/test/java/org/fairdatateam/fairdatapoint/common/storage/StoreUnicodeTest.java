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
package org.fairdatateam.fairdatapoint.common.storage;

import org.fairdatateam.fairdatapoint.BaseIntegrationTest;
import org.fairdatateam.fairdatapoint.rdf.metadata.Metadata;
import org.fairdatateam.fairdatapoint.security.acl.StoreAclService;
import org.fairdatateam.fairdatapoint.user.User;
import org.fairdatateam.fairdatapoint.user.UserRepository;
import org.fairdatateam.fairdatapoint.user.UserRole;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.acls.domain.BasePermission;
import org.springframework.security.acls.domain.ObjectIdentityImpl;
import org.springframework.security.acls.domain.PrincipalSid;
import org.springframework.security.acls.model.Acl;
import org.springframework.security.acls.model.AclCache;
import org.springframework.security.acls.model.ObjectIdentity;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The application store keeps text outside ISO-8859-1 intact (Virtuoso's narrow strings and its JDBC driver's
 * handling of wide text are where this breaks). Documents are UTF-8 bytes and keep anything, emoji included. ACL
 * identities are NVARCHAR, which with this driver reads back characters outside the Basic Multilingual Plane
 * (e.g. emoji) wrongly; they are FDP-generated metadata URIs and user UUIDs, so that is tested with BMP text only.
 * The JDBC URL must not set charset=UTF-8: with it the driver also transcodes binary parameters.
 */
public class StoreUnicodeTest extends BaseIntegrationTest {

    private static final String TEXT = "Zoë Ñúñez 東京 Ελληνικά 🧬";

    private static final String BMP_TEXT = "Zoë Ñúñez 東京 Ελληνικά";

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private StoreAclService aclService;

    @Autowired
    private AclCache aclCache;

    @Test
    public void documentsKeepUnicode() {
        final User user = userRepository.save(User.builder().uuid("unicode-user").firstName(TEXT)
                .lastName(TEXT.repeat(200)).email("unicode@example.org").role(UserRole.USER).build());
        final User loaded = userRepository.findById(user.getId()).orElseThrow();
        assertThat(loaded.getFirstName()).isEqualTo(TEXT);
        assertThat(loaded.getLastName()).isEqualTo(TEXT.repeat(200));
        assertThat(userRepository.findByEmail("unicode@example.org").map(User::getFirstName)).contains(TEXT);
        userRepository.delete(loaded);
    }

    @Test
    public void aclIdentitiesKeepUnicode() {
        final ObjectIdentity identity = new ObjectIdentityImpl(Metadata.class, "https://fdp.example.org/" + BMP_TEXT);
        aclService.grantAsOwner(identity, "user-" + BMP_TEXT, List.of(BasePermission.WRITE));
        aclCache.clearCache();
        final Acl acl = aclService.readAclById(identity);
        assertThat(acl.getObjectIdentity().getIdentifier()).isEqualTo(identity.getIdentifier());
        assertThat(acl.isGranted(List.of(BasePermission.WRITE), List.of(new PrincipalSid("user-" + BMP_TEXT)), false))
                .isTrue();
        aclService.deleteAcl(identity, true);
    }
}
