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

import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.keyvalue.annotation.KeySpace;
import org.springframework.data.keyvalue.core.AbstractKeyValueAdapter;
import org.springframework.data.keyvalue.core.ForwardingCloseableIterator;
import org.springframework.data.util.CloseableIterator;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.util.ClassUtils;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Types;
import java.util.AbstractMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static java.lang.String.format;

/**
 * Keeps entities as JSON documents in one SQL table of the application store, for Spring Data KeyValue
 * repositories. Each {@link KeySpace} holds one entity class, found by scanning the given package, so the table
 * stores no Java class names and classes can be renamed freely. Queries load a keyspace and filter it in memory,
 * which suits the FDP's small collections.
 */
public class JdbcDocumentAdapter extends AbstractKeyValueAdapter {

    private static final String KEYSPACE_AND_ID = " WHERE keyspace = ? AND id = ?";

    private static final String KEYSPACE = " WHERE keyspace = ?";

    private static final String FROM = " FROM " + StoreSchema.DOCUMENT_TABLE;

    private static final String IN_ORDER = " ORDER BY seq";

    private static final String SELECT_COUNT = "SELECT COUNT(*)" + FROM;

    private static final String SELECT_JSON = "SELECT json" + FROM;

    private static final String DELETE = "DELETE" + FROM;

    private static final String UPDATE_JSON =
            "UPDATE " + StoreSchema.DOCUMENT_TABLE + " SET json = ?" + KEYSPACE_AND_ID;

    private static final String INSERT =
            "INSERT INTO " + StoreSchema.DOCUMENT_TABLE + " (keyspace, id, json) VALUES (?, ?, ?)";

    private static final int[] INSERT_TYPES = {Types.VARCHAR, Types.NVARCHAR, Types.LONGVARBINARY};

    private static final int[] UPDATE_TYPES = {Types.LONGVARBINARY, Types.VARCHAR, Types.NVARCHAR};

    private final JdbcTemplate jdbc;

    private final JsonMapper mapper = DocumentMapper.create();

    private final Map<String, Class<?>> typesByKeyspace = new HashMap<>();

    private final Map<Class<?>, String> keyspacesByType = new HashMap<>();

    public JdbcDocumentAdapter(JdbcTemplate jdbc, String basePackage) {
        this.jdbc = jdbc;
        final ClassPathScanningCandidateComponentProvider scanner =
                new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(KeySpace.class));
        for (BeanDefinition candidate : scanner.findCandidateComponents(basePackage)) {
            final Class<?> type = ClassUtils.resolveClassName(candidate.getBeanClassName(), null);
            final String keyspace = type.getAnnotation(KeySpace.class).value();
            final Class<?> other = typesByKeyspace.put(keyspace, type);
            if (other != null) {
                throw new IllegalStateException(format("Keyspace %s is used by both %s and %s",
                        keyspace, other.getName(), type.getName()));
            }
            keyspacesByType.put(type, keyspace);
        }
    }

    public JsonMapper mapper() {
        return mapper;
    }

    /** The entity class stored in a keyspace. */
    public Class<?> typeOf(String keyspace) {
        final Class<?> type = typesByKeyspace.get(keyspace);
        if (type == null) {
            throw new IllegalArgumentException("Unknown keyspace " + keyspace);
        }
        return type;
    }

    private Object read(byte[] json, String keyspace) {
        return DocumentMapper.reader(mapper, typeOf(keyspace), this::resolve).readValue(json);
    }

    private Object resolve(Class<?> type, String id) {
        final String keyspace = keyspacesByType.get(type);
        if (keyspace == null) {
            throw new IllegalArgumentException("Not a stored entity: " + type.getName());
        }
        return get(id, keyspace);
    }

    /**
     * Stores the item: updated in place if it exists, so it keeps its position in listings, otherwise inserted.
     * Returns null rather than reading the previous version first (nothing here uses it).
     */
    @Override
    public Object put(Object id, Object item, String keyspace) {
        typeOf(keyspace);
        final byte[] json = mapper.writeValueAsBytes(item);
        // bound as binary explicitly: the driver would otherwise treat a byte[] as text and transcode it
        final int updated = jdbc.update(UPDATE_JSON,
                new Object[] {json, keyspace, id.toString()}, UPDATE_TYPES);
        if (updated == 0) {
            try {
                jdbc.update(INSERT,
                        new Object[] {keyspace, id.toString(), json}, INSERT_TYPES);
            }
            catch (DataIntegrityViolationException exception) {
                // inserted concurrently since the update
                jdbc.update(UPDATE_JSON,
                        new Object[] {json, keyspace, id.toString()}, UPDATE_TYPES);
            }
        }
        return null;
    }

    @Override
    public boolean contains(Object id, String keyspace) {
        final Long count = jdbc.queryForObject(SELECT_COUNT + KEYSPACE_AND_ID, Long.class,
                keyspace, id.toString());
        return count != null && count > 0;
    }

    @Override
    public Object get(Object id, String keyspace) {
        final List<byte[]> found = jdbc.queryForList(SELECT_JSON + KEYSPACE_AND_ID, byte[].class,
                keyspace, id.toString());
        return found.isEmpty() ? null : read(found.getFirst(), keyspace);
    }

    @Override
    public Object delete(Object id, String keyspace) {
        final Object previous = get(id, keyspace);
        if (previous != null) {
            jdbc.update(DELETE + KEYSPACE_AND_ID, keyspace, id.toString());
        }
        return previous;
    }

    @Override
    public Iterable<Object> getAllOf(String keyspace) {
        return jdbc.query(SELECT_JSON + KEYSPACE + IN_ORDER, (row, index) -> read(row.getBytes(1), keyspace),
                keyspace);
    }

    @Override
    public CloseableIterator<Map.Entry<Object, Object>> entries(String keyspace) {
        final List<Map.Entry<Object, Object>> entries = jdbc.query("SELECT id, json" + FROM + KEYSPACE + IN_ORDER,
                (row, index) -> {
                    return new AbstractMap.SimpleEntry<>(row.getString(1), read(row.getBytes(2), keyspace));
                }, keyspace);
        return new ForwardingCloseableIterator<>(entries.iterator());
    }

    @Override
    public void deleteAllOf(String keyspace) {
        jdbc.update(DELETE + KEYSPACE, keyspace);
    }

    /**
     * Refused: it would delete every document of every keyspace. Spring Data calls it only when an application context
     * closes (see DocumentStoreConfig); a reset deletes keyspace by keyspace.
     */
    @Override
    public void clear() {
        throw new UnsupportedOperationException("The application store is never emptied all at once");
    }

    @Override
    public long count(String keyspace) {
        final Long count = jdbc.queryForObject(SELECT_COUNT + KEYSPACE, Long.class, keyspace);
        return count == null ? 0 : count;
    }

    @Override
    public void destroy() {
        // the connection pool belongs to Spring
    }
}
