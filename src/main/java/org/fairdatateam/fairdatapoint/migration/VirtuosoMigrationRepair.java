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
package org.fairdatateam.fairdatapoint.migration;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.fairdatateam.fairdatapoint.Profiles;
import org.fairdatateam.fairdatapoint.migration.triplestore.production.Rdf_Migration_0003_FDPO;
import org.fairdatateam.fairdatapoint.rdf.RdfRepositoryProperties;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.DependsOn;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Fork, Virtuoso only: re-applies triplestore migration 3 (FDP-O compliance) at every start.
 *
 * <p>Before the fix in MigrationStatements, migration 3 could not remove statements from Virtuoso (SP031): it added
 * the FDP-O types but left the legacy r3d:Repository type and the old dct:conformsTo on the FDP, and it was
 * recorded as done, so it never runs again by itself. It only rewrites legacy vocabulary, so once a store is clean
 * this is a few queries that change nothing.</p>
 */
@Slf4j
@Component
@Profile(Profiles.PRODUCTION)
@DependsOn("rdfProductionMigrationRunner")
@RequiredArgsConstructor
public class VirtuosoMigrationRepair implements InitializingBean {

    private final RdfRepositoryProperties repositoryProperties;

    private final Rdf_Migration_0003_FDPO fdpoMigration;

    @Override
    public void afterPropertiesSet() {
        if (repositoryProperties.getType() == RdfRepositoryProperties.TYPE_VIRTUOSO) {
            log.info("Re-applying triplestore migration 3 (FDP-O compliance) to repair Virtuoso stores");
            fdpoMigration.runMigration();
        }
    }
}
