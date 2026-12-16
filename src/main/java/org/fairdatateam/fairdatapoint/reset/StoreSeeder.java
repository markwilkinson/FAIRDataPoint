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
package org.fairdatateam.fairdatapoint.reset;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.fairdatateam.fairdatapoint.rdf.schema.MetadataSchemaRepository;
import org.fairdatateam.fairdatapoint.resource.ResourceDefinitionRepository;
import org.fairdatateam.fairdatapoint.user.UserRepository;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.stereotype.Component;

/**
 * Writes the factory defaults when the application store is empty: a new installation (Mongo-free FDP). Replaces
 * the Mongock migrations, which built the same starting state in MongoDB.
 */
@Slf4j
@Component(StoreSeeder.BEAN)
@RequiredArgsConstructor
public class StoreSeeder implements InitializingBean {

    public static final String BEAN = "storeSeeder";

    private final ResetService resetService;

    private final UserRepository userRepository;

    private final ResourceDefinitionRepository resourceDefinitionRepository;

    private final MetadataSchemaRepository metadataSchemaRepository;

    @Override
    public void afterPropertiesSet() throws Exception {
        if (userRepository.count() == 0 && resourceDefinitionRepository.count() == 0
                && metadataSchemaRepository.count() == 0) {
            resetService.seedEmptyStore();
        }
    }
}
