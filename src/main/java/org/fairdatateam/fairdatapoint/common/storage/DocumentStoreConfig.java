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

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.keyvalue.core.KeyValueTemplate;
import org.springframework.data.map.repository.config.EnableMapRepositories;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The application store (Mongo-free FDP): users, settings, schemas, memberships, ACLs and the other entities MongoDB
 * used to hold, kept in a separate Virtuoso over SQL (spring.datasource.*). Never the metadata repository: that one
 * is open to caller-written SPARQL.
 */
@Configuration
@EnableMapRepositories(basePackages = DocumentStoreConfig.BASE_PACKAGE,
        keyValueTemplateRef = DocumentStoreConfig.TEMPLATE)
public class DocumentStoreConfig {

    public static final String BASE_PACKAGE = "org.fairdatateam.fairdatapoint";

    /**
     * The name @EnableMapRepositories looks for: with a bean of that name defined here, it does not register its
     * default in-memory template.
     */
    public static final String TEMPLATE = "mapKeyValueTemplate";

    @Bean
    public JdbcDocumentAdapter documentAdapter(JdbcTemplate jdbcTemplate) {
        StoreSchema.ensure(jdbcTemplate);
        return new JdbcDocumentAdapter(jdbcTemplate, BASE_PACKAGE);
    }

    /**
     * KeyValueTemplate empties its adapter when the application context closes, which suits Spring Data's in-memory
     * maps. Here that deleted the whole application store on every shutdown, so this template leaves it alone.
     */
    @Bean(TEMPLATE)
    public KeyValueTemplate keyValueTemplate(JdbcDocumentAdapter documentAdapter) {
        return new KeyValueTemplate(documentAdapter) {
            @Override
            public void destroy() {
                // the documents outlive the application
            }
        };
    }
}
