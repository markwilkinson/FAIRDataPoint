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
package org.fairdatateam.fairdatapoint.resource;

import org.fairdatateam.fairdatapoint.common.storage.FdpRepository;

import java.util.List;
import java.util.Optional;

public interface ResourceDefinitionRepository extends FdpRepository<ResourceDefinition, String> {

    Optional<ResourceDefinition> findByUuid(String uuid);

    Optional<ResourceDefinition> findByName(String name);

    Optional<ResourceDefinition> findByUrlPrefix(String urlPrefix);

    /** A filter in Java, not a derived query: the Mongo-free store has no CONTAINING keyword. */
    default List<ResourceDefinition> findByMetadataSchemaUuidsIsContaining(String metadataSchemaUuid) {
        return findAll().stream()
                .filter(definition -> definition.getMetadataSchemaUuids().contains(metadataSchemaUuid))
                .toList();
    }

}
