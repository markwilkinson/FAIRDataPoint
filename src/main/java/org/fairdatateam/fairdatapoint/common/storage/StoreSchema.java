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

import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

/**
 * The tables of the application store (Mongo-free FDP): a separate Virtuoso used over SQL. One table holds every
 * entity as a JSON document; the others are Spring Security's standard ACL tables. Created on first start.
 *
 * <p>Text columns are NVARCHAR: Virtuoso's narrow VARCHAR does not keep characters outside ISO-8859-1. Documents
 * are UTF-8 bytes (LONG VARBINARY): the database never looks inside them, and the JDBC driver fails reading long
 * wide text (LONG NVARCHAR). The seq column records when a document was first stored: documents are listed in that
 * order, as MongoDB listed them.</p>
 */
@Slf4j
public final class StoreSchema {

    public static final String DOCUMENT_TABLE = "fdp_document";

    private static final List<Table> TABLES = List.of(
            new Table(DOCUMENT_TABLE, List.of(
                    "CREATE TABLE fdp_document (keyspace VARCHAR(100) NOT NULL, id NVARCHAR(255) NOT NULL,"
                            + " seq BIGINT IDENTITY, json LONG VARBINARY NOT NULL, PRIMARY KEY (keyspace, id))")),
            new Table("acl_sid", List.of(
                    "CREATE TABLE acl_sid (id BIGINT IDENTITY, principal SMALLINT NOT NULL,"
                            + " sid NVARCHAR(255) NOT NULL, PRIMARY KEY (id))",
                    "CREATE UNIQUE INDEX acl_sid_uk ON acl_sid (sid, principal)")),
            new Table("acl_class", List.of(
                    "CREATE TABLE acl_class (id BIGINT IDENTITY, class VARCHAR(255) NOT NULL,"
                            + " class_id_type VARCHAR(100), PRIMARY KEY (id))",
                    "CREATE UNIQUE INDEX acl_class_uk ON acl_class (class)")),
            new Table("acl_object_identity", List.of(
                    "CREATE TABLE acl_object_identity (id BIGINT IDENTITY, object_id_class BIGINT NOT NULL,"
                            + " object_id_identity NVARCHAR(1000) NOT NULL, parent_object BIGINT, owner_sid BIGINT,"
                            + " entries_inheriting SMALLINT NOT NULL, PRIMARY KEY (id),"
                            + " FOREIGN KEY (parent_object) REFERENCES acl_object_identity (id),"
                            + " FOREIGN KEY (object_id_class) REFERENCES acl_class (id),"
                            + " FOREIGN KEY (owner_sid) REFERENCES acl_sid (id))",
                    "CREATE UNIQUE INDEX acl_object_identity_uk"
                            + " ON acl_object_identity (object_id_class, object_id_identity)")),
            new Table("acl_entry", List.of(
                    "CREATE TABLE acl_entry (id BIGINT IDENTITY, acl_object_identity BIGINT NOT NULL,"
                            + " ace_order INTEGER NOT NULL, sid BIGINT NOT NULL, mask INTEGER NOT NULL,"
                            + " granting SMALLINT NOT NULL, audit_success SMALLINT NOT NULL,"
                            + " audit_failure SMALLINT NOT NULL, PRIMARY KEY (id),"
                            + " FOREIGN KEY (acl_object_identity) REFERENCES acl_object_identity (id),"
                            + " FOREIGN KEY (sid) REFERENCES acl_sid (id))",
                    "CREATE UNIQUE INDEX acl_entry_uk ON acl_entry (acl_object_identity, ace_order)"))
    );

    private StoreSchema() {
    }

    /** Creates the tables that do not exist yet, in dependency order. */
    public static void ensure(JdbcTemplate jdbc) {
        for (Table table : TABLES) {
            if (!exists(jdbc, table.name())) {
                log.info("Creating table {} in the application store", table.name());
                table.statements().forEach(jdbc::execute);
            }
        }
    }

    private static boolean exists(JdbcTemplate jdbc, String table) {
        try {
            jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE 0 = 1", Long.class);
            return true;
        }
        catch (DataAccessException exception) {
            return false;
        }
    }

    private record Table(String name, List<String> statements) {
    }
}
