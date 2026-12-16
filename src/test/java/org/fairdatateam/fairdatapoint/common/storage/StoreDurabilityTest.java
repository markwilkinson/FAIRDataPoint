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
import org.fairdatateam.fairdatapoint.user.User;
import org.fairdatateam.fairdatapoint.user.UserRepository;
import org.fairdatateam.fairdatapoint.user.UserRole;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.keyvalue.core.KeyValueTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The application store outlives the application. Spring Data's KeyValueTemplate empties its adapter when the
 * application context closes, which suits its in-memory maps; on this store it deleted every document whenever the
 * FDP shut down, so users, settings and schemas were re-seeded from factory defaults on every start.
 */
public class StoreDurabilityTest extends BaseIntegrationTest {

    @Autowired
    private UserRepository userRepository;

    @Autowired
    @Qualifier(DocumentStoreConfig.TEMPLATE)
    private KeyValueTemplate keyValueTemplate;

    @Autowired
    private JdbcDocumentAdapter documentAdapter;

    @Test
    public void shuttingDownKeepsTheDocuments() throws Exception {
        final User user = userRepository.save(User.builder().uuid("durable-user").firstName("Durable")
                .lastName("User").email("durable@example.org").role(UserRole.USER).build());

        // what the application context does to this bean when the FDP shuts down
        keyValueTemplate.destroy();
        documentAdapter.destroy();

        assertThat(userRepository.findById(user.getId())).isPresent();
        userRepository.delete(user);
    }

    @Test
    public void theStoreCannotBeEmptiedAllAtOnce() {
        assertThatThrownBy(documentAdapter::clear).isInstanceOf(UnsupportedOperationException.class);
    }
}
