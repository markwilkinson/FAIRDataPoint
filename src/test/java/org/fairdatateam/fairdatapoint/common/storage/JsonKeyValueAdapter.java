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

import org.springframework.data.keyvalue.annotation.KeySpace;
import org.springframework.data.keyvalue.core.AbstractKeyValueAdapter;
import org.springframework.data.keyvalue.core.ForwardingCloseableIterator;
import org.springframework.data.util.CloseableIterator;
import tools.jackson.databind.json.JsonMapper;

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Spike: a KeyValue adapter that keeps every document only as JSON text, as the real store will, so each read
 * returns a fresh deserialised copy (never the instance that was saved), mapped by {@link DocumentMapper}.
 */
public class JsonKeyValueAdapter extends AbstractKeyValueAdapter {

    private record Stored(String type, String json) {
    }

    private final Map<String, Map<Object, Stored>> store = new ConcurrentHashMap<>();

    private final JsonMapper mapper;

    public JsonKeyValueAdapter() {
        this.mapper = DocumentMapper.create();
    }

    public JsonMapper mapper() {
        return mapper;
    }

    private Map<Object, Stored> keyspace(String keyspace) {
        return store.computeIfAbsent(keyspace, key -> new ConcurrentHashMap<>());
    }

    private Object read(Stored stored) {
        try {
            return DocumentMapper.reader(mapper, Class.forName(stored.type()), this::resolve).readValue(stored.json());
        }
        catch (ClassNotFoundException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private Object resolve(Class<?> type, String id) {
        return get(id, type.getAnnotation(KeySpace.class).value());
    }

    @Override
    public Object put(Object id, Object item, String keyspace) {
        final Stored previous = keyspace(keyspace).put(id,
                new Stored(item.getClass().getName(), mapper.writeValueAsString(item)));
        return previous == null ? null : read(previous);
    }

    @Override
    public boolean contains(Object id, String keyspace) {
        return keyspace(keyspace).containsKey(id);
    }

    @Override
    public Object get(Object id, String keyspace) {
        final Stored stored = keyspace(keyspace).get(id);
        return stored == null ? null : read(stored);
    }

    @Override
    public Object delete(Object id, String keyspace) {
        final Stored stored = keyspace(keyspace).remove(id);
        return stored == null ? null : read(stored);
    }

    @Override
    public Iterable<Object> getAllOf(String keyspace) {
        final List<Object> all = new ArrayList<>();
        keyspace(keyspace).values().forEach(stored -> all.add(read(stored)));
        return all;
    }

    @Override
    public CloseableIterator<Map.Entry<Object, Object>> entries(String keyspace) {
        final List<Map.Entry<Object, Object>> entries = new ArrayList<>();
        keyspace(keyspace).forEach((id, stored) -> entries.add(new AbstractMap.SimpleEntry<>(id, read(stored))));
        return new ForwardingCloseableIterator<>(entries.iterator());
    }

    @Override
    public void deleteAllOf(String keyspace) {
        keyspace(keyspace).clear();
    }

    @Override
    public void clear() {
        store.clear();
    }

    @Override
    public long count(String keyspace) {
        return keyspace(keyspace).size();
    }

    @Override
    public void destroy() {
        clear();
    }
}
