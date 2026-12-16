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
package org.fairdatateam.fairdatapoint.migration.triplestore;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationContext;

import java.util.Comparator;

/**
 * Runs the triplestore migrations that have not run yet: those numbered above the highest recorded one, in number
 * order, recording each. Behaves as spring-rdf-migration's runner did.
 */
@Slf4j
public class RdfProductionMigrationRunner {

    private final RdfMigrationRepository rdfMigrationRepository;

    private final ApplicationContext appContext;

    public RdfProductionMigrationRunner(RdfMigrationRepository rdfMigrationRepository,
                                        ApplicationContext appContext) {
        this.rdfMigrationRepository = rdfMigrationRepository;
        this.appContext = appContext;
    }

    private static RdfMigrationAnnotation annotation(Object migration) {
        return migration.getClass().getAnnotation(RdfMigrationAnnotation.class);
    }

    public void run() {
        log.info("Production Migration of RDF Store started");
        final int latest = rdfMigrationRepository.findAll().stream()
                .map(RdfMigration::getNumber)
                .max(Comparator.naturalOrder())
                .orElse(0);
        appContext.getBeansWithAnnotation(RdfMigrationAnnotation.class).values().stream()
                .filter(bean -> {
                    if (bean instanceof RdfProductionMigration) {
                        return true;
                    }
                    log.error("Defined Migration has to be type of RdfProductionMigration");
                    return false;
                })
                .filter(bean -> annotation(bean).number() > latest)
                .sorted(Comparator.comparingInt(bean -> annotation(bean).number()))
                .forEach(bean -> {
                    final RdfMigrationAnnotation meta = annotation(bean);
                    log.info("Production Migration (n. {}) started", meta.number());
                    ((RdfProductionMigration) bean).runMigration();
                    rdfMigrationRepository.save(new RdfMigration(meta.number(), meta.name(), meta.description()));
                    log.info("Production Migration (n. {}) ended", meta.number());
                });
        log.info("Production Migration of RDF Store ended");
    }
}
