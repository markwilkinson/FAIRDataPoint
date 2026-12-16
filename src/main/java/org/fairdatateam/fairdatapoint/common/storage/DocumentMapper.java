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

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.PropertyAccessor;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.annotation.Transient;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.cfg.MapperConfig;
import tools.jackson.databind.introspect.Annotated;
import tools.jackson.databind.introspect.AnnotatedMember;
import tools.jackson.databind.introspect.AnnotatedParameter;
import tools.jackson.databind.introspect.NopAnnotationIntrospector;
import tools.jackson.databind.json.JsonMapper;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Parameter;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The JSON mapping used to store entities as documents (Mongo-free FDP).
 *
 * <p>Storage is field-based and deliberately blind to Jackson annotations: those on the entities shape the REST
 * API (for example {@code @JsonIgnore} on an id) and must not change what is stored. Only Spring Data's own
 * mapping annotations count, as they did with Mongo: {@code @Transient} fields are not stored, and a
 * {@code @PersistenceCreator} constructor is used to rebuild an entity that has no no-argument constructor.</p>
 *
 * <p>A {@link StoredReference} field is written as the referenced entity's id. Reading it back needs a
 * {@link ReferenceResolver}, so documents are read through {@link #reader}.</p>
 */
public final class DocumentMapper {

    private DocumentMapper() {
    }

    public static JsonMapper create() {
        return JsonMapper.builder()
                .changeDefaultVisibility(visibility -> {
                    return visibility
                            .withVisibility(PropertyAccessor.ALL, JsonAutoDetect.Visibility.NONE)
                            .withVisibility(PropertyAccessor.FIELD, JsonAutoDetect.Visibility.ANY);
                })
                .annotationIntrospector(new StorageIntrospector())
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .build();
    }

    /** A reader for stored documents of the given type that loads {@link StoredReference} fields with resolver. */
    public static ObjectReader reader(JsonMapper mapper, Class<?> type, ReferenceResolver resolver) {
        return mapper.readerFor(type).withAttribute(ReferenceResolver.class, resolver);
    }

    /** Reads Spring Data mapping annotations, and {@link StoredReference}, only. */
    private static final class StorageIntrospector extends NopAnnotationIntrospector {

        @Override
        public boolean hasIgnoreMarker(MapperConfig<?> config, AnnotatedMember member) {
            return member.hasAnnotation(Transient.class);
        }

        @Override
        public JsonCreator.Mode findCreatorAnnotation(MapperConfig<?> config, Annotated annotated) {
            if (annotated.hasAnnotation(PersistenceCreator.class)) {
                return JsonCreator.Mode.PROPERTIES;
            }
            return null;
        }

        @Override
        public String findImplicitPropertyName(MapperConfig<?> config, AnnotatedMember member) {
            if (member instanceof AnnotatedParameter parameter
                    && parameter.getOwner().getMember() instanceof Executable executable) {
                final Parameter reflected = executable.getParameters()[parameter.getIndex()];
                if (reflected.isNamePresent() && executable instanceof Constructor<?>) {
                    return reflected.getName();
                }
            }
            return null;
        }

        @Override
        public Object findSerializer(MapperConfig<?> config, Annotated annotated) {
            if (annotated.hasAnnotation(StoredReference.class)) {
                return new ReferenceSerializer();
            }
            return null;
        }

        @Override
        public Object findDeserializer(MapperConfig<?> config, Annotated annotated) {
            if (annotated.hasAnnotation(StoredReference.class)) {
                return new ReferenceDeserializer(annotated.getRawType());
            }
            return null;
        }
    }

    /** Writes a referenced entity as its Spring Data {@code @Id}. */
    private static final class ReferenceSerializer extends ValueSerializer<Object> {

        private static final Map<Class<?>, Field> ID_FIELDS = new ConcurrentHashMap<>();

        @Override
        public void serialize(Object value, JsonGenerator generator, SerializationContext context) {
            final Object id;
            try {
                id = ID_FIELDS.computeIfAbsent(value.getClass(), ReferenceSerializer::idField).get(value);
            }
            catch (IllegalAccessException exception) {
                throw new IllegalStateException(exception);
            }
            if (id == null) {
                throw new IllegalStateException(
                        "Cannot store a reference to an unsaved " + value.getClass().getSimpleName());
            }
            generator.writeString(id.toString());
        }

        private static Field idField(Class<?> type) {
            for (Class<?> current = type; current != null; current = current.getSuperclass()) {
                for (Field field : current.getDeclaredFields()) {
                    if (field.isAnnotationPresent(Id.class)) {
                        field.setAccessible(true);
                        return field;
                    }
                }
            }
            throw new IllegalStateException("No @Id field in " + type.getName());
        }
    }

    /** Reads a referenced entity's id and loads the entity as it is now. */
    private static final class ReferenceDeserializer extends ValueDeserializer<Object> {

        private final Class<?> type;

        private ReferenceDeserializer(Class<?> type) {
            this.type = type;
        }

        @Override
        public Object deserialize(JsonParser parser, DeserializationContext context) {
            final ReferenceResolver resolver = (ReferenceResolver) context.getAttribute(ReferenceResolver.class);
            if (resolver == null) {
                throw new IllegalStateException("Stored documents must be read with DocumentMapper.reader");
            }
            return resolver.resolve(type, parser.getValueAsString());
        }
    }
}
