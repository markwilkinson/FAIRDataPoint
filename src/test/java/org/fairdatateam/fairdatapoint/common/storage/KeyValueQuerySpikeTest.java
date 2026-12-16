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

import org.fairdatateam.fairdatapoint.index.entry.IndexEntry;
import org.fairdatateam.fairdatapoint.index.entry.IndexEntryPermit;
import org.fairdatateam.fairdatapoint.index.entry.IndexEntryRepository;
import org.fairdatateam.fairdatapoint.index.entry.IndexEntryState;
import org.fairdatateam.fairdatapoint.index.event.Event;
import org.fairdatateam.fairdatapoint.index.event.EventRepository;
import org.fairdatateam.fairdatapoint.index.event.EventType;
import org.fairdatateam.fairdatapoint.index.event.IncomingPing;
import org.fairdatateam.fairdatapoint.index.event.MetadataRetrieval;
import org.fairdatateam.fairdatapoint.index.http.Exchange;
import org.fairdatateam.fairdatapoint.index.settings.IndexSettings;
import org.fairdatateam.fairdatapoint.index.settings.IndexSettingsRepository;
import org.fairdatateam.fairdatapoint.migration.mongodb.development.IndexEntryFixtures;
import org.fairdatateam.fairdatapoint.migration.mongodb.development.MembershipFixtures;
import org.fairdatateam.fairdatapoint.migration.mongodb.development.MetadataSchemaFixtures;
import org.fairdatateam.fairdatapoint.migration.mongodb.development.ResourceDefinitionFixtures;
import org.fairdatateam.fairdatapoint.migration.mongodb.development.SearchSavedQueryFixtures;
import org.fairdatateam.fairdatapoint.migration.mongodb.development.SettingsFixtures;
import org.fairdatateam.fairdatapoint.rdf.metadata.Metadata;
import org.fairdatateam.fairdatapoint.rdf.metadata.MetadataState;
import org.fairdatateam.fairdatapoint.rdf.metadata.MetadataStateRepository;
import org.fairdatateam.fairdatapoint.rdf.schema.MetadataSchema;
import org.fairdatateam.fairdatapoint.rdf.schema.MetadataSchemaDraft;
import org.fairdatateam.fairdatapoint.rdf.schema.MetadataSchemaDraftRepository;
import org.fairdatateam.fairdatapoint.rdf.schema.MetadataSchemaRepository;
import org.fairdatateam.fairdatapoint.resource.ResourceDefinition;
import org.fairdatateam.fairdatapoint.resource.ResourceDefinitionRepository;
import org.fairdatateam.fairdatapoint.search.SearchSavedQuery;
import org.fairdatateam.fairdatapoint.search.SearchSavedQueryRepository;
import org.fairdatateam.fairdatapoint.security.apikey.ApiKey;
import org.fairdatateam.fairdatapoint.security.apikey.ApiKeyRepository;
import org.fairdatateam.fairdatapoint.security.membership.Membership;
import org.fairdatateam.fairdatapoint.security.membership.MembershipRepository;
import org.fairdatateam.fairdatapoint.settings.Settings;
import org.fairdatateam.fairdatapoint.settings.SettingsRepository;
import org.fairdatateam.fairdatapoint.user.User;
import org.fairdatateam.fairdatapoint.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.keyvalue.core.KeyValueTemplate;
import org.springframework.data.keyvalue.repository.support.KeyValueRepositoryFactory;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Spike (Mongo-free FDP): can Spring Data KeyValue run every derived query method of the 12 real repository
 * interfaces, over a store that round-trips documents through JSON? Expected results are computed with plain Java
 * predicates over the same documents. Each repository is its own test so all problems show at once.
 */
public class KeyValueQuerySpikeTest {

    private static final PageRequest ALL = PageRequest.of(0, 1000);

    private JsonKeyValueAdapter adapter;

    private KeyValueRepositoryFactory factory;

    @BeforeEach
    public void setup() {
        adapter = new JsonKeyValueAdapter();
        factory = new KeyValueRepositoryFactory(new KeyValueTemplate(adapter));
    }

    private static <T> List<String> ids(Iterable<T> items, Function<T, String> id) {
        return StreamSupport.stream(items.spliterator(), false).map(id).sorted().toList();
    }

    private static <T> List<String> expected(Collection<T> all, Predicate<T> filter, Function<T, String> id) {
        return all.stream().filter(filter).map(id).sorted().toList();
    }

    /** Every stored document must read back with the same JSON (nothing lost or altered). */
    private <T> void assertRoundTrip(T original, Optional<T> loaded) {
        assertThat(loaded).isPresent();
        // field by field, so a field the mapping silently drops (e.g. an id) is caught
        assertThat(loaded.get()).usingRecursiveComparison().isEqualTo(original);
    }

    @Test
    public void users() {
        final UserRepository repository = factory.getRepository(UserRepository.class);
        final User albert = repository.save(User.builder().uuid("u1").email("albert@example.com").build());
        repository.save(User.builder().uuid("u2").email("nikola@example.com").build());
        assertRoundTrip(albert, repository.findById(albert.getId()));
        assertThat(repository.findByUuid("u2").map(User::getEmail)).contains("nikola@example.com");
        assertThat(repository.findByEmail("albert@example.com").map(User::getUuid)).contains("u1");
        assertThat(repository.findByEmail("nobody@example.com")).isEmpty();
        assertThat(repository.count()).isEqualTo(2);
    }

    @Test
    public void apiKeys() {
        final ApiKeyRepository repository = factory.getRepository(ApiKeyRepository.class);
        final ApiKey key = repository.save(ApiKey.builder().uuid("k1").userUuid("u1").token("t1").build());
        repository.save(ApiKey.builder().uuid("k2").userUuid("u1").token("t2").build());
        repository.save(ApiKey.builder().uuid("k3").userUuid("u2").token("t3").build());
        assertRoundTrip(key, repository.findById(key.getId()));
        assertThat(ids(repository.findByUserUuid("u1"), ApiKey::getUuid)).containsExactly("k1", "k2");
        assertThat(repository.findByUuid("k3").map(ApiKey::getToken)).contains("t3");
        assertThat(repository.findByToken("t2").map(ApiKey::getUuid)).contains("k2");
    }

    @Test
    public void memberships() {
        final MembershipRepository repository = factory.getRepository(MembershipRepository.class);
        final MembershipFixtures fixtures = new MembershipFixtures();
        final Membership owner = repository.save(fixtures.owner());
        repository.save(fixtures.dataProvider());
        assertRoundTrip(owner, repository.findById(owner.getId()));
        assertThat(repository.findByUuid(owner.getUuid()).map(Membership::getName)).contains(owner.getName());
    }

    @Test
    public void settings() {
        final SettingsRepository repository = factory.getRepository(SettingsRepository.class);
        final Settings settings = repository.save(SettingsFixtures.settings());
        assertRoundTrip(settings, repository.findById(settings.getId()));
        assertThat(repository.findFirstBy()).isPresent();
        final IndexSettingsRepository indexRepository = factory.getRepository(IndexSettingsRepository.class);
        assertThat(indexRepository.findFirstBy()).isEmpty();
        final IndexSettings indexSettings = indexRepository.save(new IndexSettings());
        assertRoundTrip(indexSettings, indexRepository.findById(indexSettings.getId()));
        assertThat(indexRepository.findFirstBy()).isPresent();
    }

    @Test
    public void metadataSchemas() {
        final MetadataSchemaRepository repository = factory.getRepository(MetadataSchemaRepository.class);
        final MetadataSchemaFixtures fixtures = new MetadataSchemaFixtures();
        final MetadataSchema v1 = fixtures.customSchemaV1(false);
        final MetadataSchema v2 = fixtures.customSchemaV2(v1, false);
        final MetadataSchema v3 = fixtures.customSchemaV3(v2, true);
        final MetadataSchema imported = fixtures.datasetSchema();
        imported.setImportedFrom("https://example.org/fdp");
        final List<MetadataSchema> all = List.of(fixtures.resourceSchema(), fixtures.fdpSchema(),
                fixtures.catalogSchema(), imported, v1, v2, v3);
        repository.saveAll(all);
        assertRoundTrip(v2, repository.findById(v2.getId()));
        final Function<MetadataSchema, String> id = MetadataSchema::getVersionUuid;
        assertThat(ids(repository.findByUuid(v1.getUuid()), id))
                .isEqualTo(expected(all, s -> s.getUuid().equals(v1.getUuid()), id));
        assertThat(repository.findByVersionUuid(v2.getVersionUuid()).map(id)).contains(v2.getVersionUuid());
        assertThat(repository.findByUuidAndVersionString(v3.getUuid(), v3.getVersionString()).map(id))
                .contains(v3.getVersionUuid());
        assertThat(repository.findByUuidAndLatestIsTrue(v1.getUuid()).map(id)).contains(v3.getVersionUuid());
        assertThat(ids(repository.findAllByPublishedIsTrue(), id))
                .isEqualTo(expected(all, MetadataSchema::isPublished, id));
        assertThat(ids(repository.findAllByLatestIsTrue(), id))
                .isEqualTo(expected(all, MetadataSchema::isLatest, id));
        final String extended = fixtures.resourceSchema().getUuid();
        assertThat(ids(repository.findAllByExtendSchemasContains(extended), id))
                .isNotEmpty()
                .isEqualTo(expected(all, s -> s.getExtendSchemas().contains(extended), id));
        assertThat(repository.findByPreviousVersionUuid(v1.getVersionUuid()).map(id)).contains(v2.getVersionUuid());
        assertThat(ids(repository.findAllByImportedFromIsNotNull(), id)).containsExactly(imported.getVersionUuid());
    }

    @Test
    public void metadataSchemaDrafts() {
        final MetadataSchemaDraftRepository repository = factory.getRepository(MetadataSchemaDraftRepository.class);
        final MetadataSchemaDraft draft = repository.save(new MetadataSchemaFixtures().customSchemaDraft1());
        assertRoundTrip(draft, repository.findById(draft.getId()));
        assertThat(repository.findByUuid(draft.getUuid())).isPresent();
    }

    @Test
    public void resourceDefinitions() {
        final ResourceDefinitionRepository repository = factory.getRepository(ResourceDefinitionRepository.class);
        final ResourceDefinitionFixtures fixtures = new ResourceDefinitionFixtures();
        final List<ResourceDefinition> all = List.of(fixtures.fdpDefinition(), fixtures.catalogDefinition(),
                fixtures.datasetDefinition(), fixtures.distributionDefinition());
        repository.saveAll(all);
        final ResourceDefinition catalog = all.get(1);
        assertRoundTrip(catalog, repository.findById(catalog.getId()));
        assertThat(repository.findByUuid(catalog.getUuid()).map(ResourceDefinition::getName))
                .contains(catalog.getName());
        assertThat(repository.findByName(catalog.getName())).isPresent();
        assertThat(repository.findByUrlPrefix(catalog.getUrlPrefix()).map(ResourceDefinition::getUuid))
                .contains(catalog.getUuid());
        final String schemaUuid = catalog.getMetadataSchemaUuids().get(0);
        assertThat(ids(repository.findByMetadataSchemaUuidsIsContaining(schemaUuid), ResourceDefinition::getUuid))
                .isNotEmpty()
                .isEqualTo(expected(all, d -> d.getMetadataSchemaUuids().contains(schemaUuid),
                        ResourceDefinition::getUuid));
    }

    @Test
    public void metadataStates() {
        final MetadataStateRepository repository = factory.getRepository(MetadataStateRepository.class);
        repository.save(new Metadata(null, "http://fdp/a", MetadataState.PUBLISHED));
        repository.save(new Metadata(null, "http://fdp/b", MetadataState.DRAFT));
        repository.save(new Metadata(null, "http://fdp/c", MetadataState.DRAFT));
        assertThat(repository.findByUri("http://fdp/b").map(Metadata::getState)).contains(MetadataState.DRAFT);
        assertThat(ids(repository.findByUriIn(List.of("http://fdp/a", "http://fdp/c", "http://fdp/x")),
                Metadata::getUri)).containsExactly("http://fdp/a", "http://fdp/c");
    }

    @Test
    public void savedQueries() {
        final SearchSavedQueryRepository repository = factory.getRepository(SearchSavedQueryRepository.class);
        final SearchSavedQuery query = repository.save(new SearchSavedQueryFixtures().savedQueryPublic01());
        assertRoundTrip(query, repository.findById(query.getId()));
        assertThat(repository.findByUuid(query.getUuid())).isPresent();
    }

    @Test
    public void indexEntries() {
        final IndexEntryRepository repository = factory.getRepository(IndexEntryRepository.class);
        final IndexEntryFixtures fixtures = new IndexEntryFixtures();
        final List<IndexEntry> all = List.of(fixtures.entryActive(), fixtures.entryActive2(),
                fixtures.entryInactive(), fixtures.entryUnreachable(), fixtures.entryInvalid(),
                fixtures.entryUnknown(), fixtures.entryRejected(), fixtures.entryPending());
        repository.saveAll(all);
        assertRoundTrip(all.get(0), repository.findById(all.get(0).getId()));
        final Function<IndexEntry, String> id = IndexEntry::getUuid;
        final List<IndexEntryPermit> accepted = List.of(IndexEntryPermit.ACCEPTED);
        final IndexEntryState active = IndexEntryState.Valid;
        final Instant when = Instant.now().minus(7, ChronoUnit.DAYS);
        final Predicate<IndexEntry> isActive = e -> e.getState() == active && accepted.contains(e.getPermit());
        final Predicate<IndexEntry> before = e -> e.getLastRetrievalTime() != null
                && e.getLastRetrievalTime().isBefore(when);
        final Predicate<IndexEntry> after = e -> e.getLastRetrievalTime() != null
                && e.getLastRetrievalTime().isAfter(when);

        assertThat(repository.findByUuid(all.get(2).getUuid())).isPresent();
        assertThat(repository.findByClientUrl(all.get(3).getClientUrl()).map(id)).contains(all.get(3).getUuid());

        final Page<IndexEntry> activePage = repository.findAllByStateEqualsAndPermitIn(ALL, active, accepted);
        assertThat(ids(activePage.getContent(), id)).isNotEmpty().isEqualTo(expected(all, isActive, id));
        assertThat(activePage.getTotalElements()).isEqualTo(expected(all, isActive, id).size());
        assertThat(ids(repository.findAllByStateEqualsAndLastRetrievalTimeBeforeAndPermitIn(ALL, active, when,
                accepted).getContent(), id)).isEqualTo(expected(all, isActive.and(before), id));
        assertThat(ids(repository.findAllByStateEqualsAndLastRetrievalTimeAfterAndPermitIn(ALL, active, when,
                accepted).getContent(), id)).isEqualTo(expected(all, isActive.and(after), id));
        assertThat(ids(repository.findAllByPermitIn(ALL, accepted).getContent(), id))
                .isEqualTo(expected(all, e -> accepted.contains(e.getPermit()), id));
        assertThat(ids(repository.findAllByPermitIn(accepted), id))
                .isEqualTo(expected(all, e -> accepted.contains(e.getPermit()), id));
        assertThat(repository.countAllByPermitIn(accepted))
                .isEqualTo(expected(all, e -> accepted.contains(e.getPermit()), id).size());
        assertThat(repository.countAllByStateEqualsAndPermitIn(active, accepted))
                .isEqualTo(expected(all, isActive, id).size());
        assertThat(repository.countAllByStateEqualsAndLastRetrievalTimeAfterAndPermitIn(active, when, accepted))
                .isEqualTo(expected(all, isActive.and(after), id).size());
        assertThat(repository.countAllByStateEqualsAndLastRetrievalTimeBeforeAndPermitIn(active, when, accepted))
                .isEqualTo(expected(all, isActive.and(before), id).size());

        // paging and sorting as the admin list uses them
        final Page<IndexEntry> firstTwo = repository.findAllByPermitIn(PageRequest.of(0, 2), accepted);
        assertThat(firstTwo.getContent()).hasSize(2);
        assertThat(firstTwo.getTotalElements()).isEqualTo(expected(all, e -> accepted.contains(e.getPermit()),
                id).size());
    }

    @Test
    public void events() {
        final IndexEntryRepository entries = factory.getRepository(IndexEntryRepository.class);
        final EventRepository repository = factory.getRepository(EventRepository.class);
        final IndexEntry entry = entries.save(new IndexEntryFixtures().entryActive());

        final Exchange exchange = new Exchange();
        exchange.setRemoteAddr("192.0.2.1");
        final IncomingPing ping = new IncomingPing();
        ping.setExchange(exchange);
        final Event pingEvent = repository.save(new Event(1, ping));
        final Event retrieval = repository.save(new Event(1, pingEvent, entry, new MetadataRetrieval()));
        retrieval.setFinished(Instant.now());
        repository.save(retrieval);

        assertThat(ids(repository.getAllByType(EventType.IncomingPing), e -> e.getUuid().toString()))
                .containsExactly(pingEvent.getUuid().toString());
        assertThat(ids(repository.getAllByFinishedIsNull(), e -> e.getUuid().toString()))
                .containsExactly(pingEvent.getUuid().toString());
        // nested path through a field that is null on non-ping events
        assertThat(repository.findAllByIncomingPingExchangeRemoteAddrAndCreatedAfter("192.0.2.1",
                Instant.now().minus(1, ChronoUnit.HOURS))).hasSize(1);
        // reference by @DBRef in Mongo; here the caller passes a freshly loaded copy of the entry
        final IndexEntry freshCopy = entries.findById(entry.getId()).orElseThrow();
        assertThat(repository.getAllByRelatedTo(freshCopy, ALL).getContent()).hasSize(1);
        assertRoundTrip(retrieval, repository.findById(retrieval.getId()));

        // the entry changes after the event was stored (as processMetadataRetrieval does): with @DBRef the
        // event still points at the entry, and loading the event shows the entry as it is now
        final IndexEntry changed = entries.findById(entry.getId()).orElseThrow();
        changed.setLastRetrievalTime(Instant.now().plus(1, ChronoUnit.DAYS));
        entries.save(changed);
        assertThat(repository.getAllByRelatedTo(changed, ALL).getContent()).hasSize(1);
        assertThat(repository.findById(retrieval.getId()).orElseThrow().getRelatedTo().getLastRetrievalTime())
                .isEqualTo(changed.getLastRetrievalTime());
    }
}
