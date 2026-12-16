# Handoff: a FAIR Data Point without MongoDB, keeping its data in Virtuoso

Written 2026-12-16, at the end of a Sextans-Suite session, to start the design discussion in this
codebase. Nothing here is decided except the goal and the separate-instance constraint below; the
design choices are listed at the end for Mark to make.

## The decision

Mark decided (2026-12-16) to build a version of the FDP with MongoDB removed. Everything the FDP
keeps in Mongo today moves into Virtuoso, using the same `fairdatasystems/virtuoso` image that
already holds the metadata.

This is a deliberate long-lived fork. Mark is in daily contact with the FDP core team. They have no
plan to drop Mongo, and at most may move to PostgreSQL, which swaps one database dependency for
another rather than reducing them. Mark accepts the cost of keeping the fork in step with upstream.
The design should keep that cost low, not reopen the question.

## Why

1. **The MongoDB image dominates our vulnerability register.** In the 2026-12-16 scan of the
   Sextans images, `mdb` is 76 of the 119 register rows (1 CRITICAL, 29 HIGH, 35 MEDIUM), more
   than all other images together. `fdpserv2`, this FDP, has 1. To be accurate: all 76 `mdb` rows
   are judged NOT REACHABLE in our deployment. Most are in the bundled Go tools (`mongodump` and
   others) and `gosu`, which the server never runs. So the cost is not that we are exposed. The
   cost is:
   - **Recurring triage.** Every scan needs these rows reviewed and justified again. Mark scans and
     patches every image before it goes to users, across several projects.
   - **A big image to patch.** `mdb` is a general-purpose Debian/Ubuntu-based image, the largest
     thing we patch.
   - **What partners see.** The register is published for partners, and 76 rows on one component
     is what they see first.
2. **Fewer moving parts.** Each install runs one database technology instead of two. There is one
   kind of backup, one kind of credential, and one less image to rebuild, push and pin. This FDP
   already talks to Virtuoso through RDF4J (the fork's Virtuoso repository type), so no new client
   technology is needed.
3. **Fewer Java dependencies in `fdpserv2`.** These go away:
   - `spring-boot-starter-data-mongodb` and the MongoDB driver;
   - `spring-security-acl-mongodb` (a small third-party library);
   - Mongock and its Spring Data driver.

   Each is one less thing for Trivy to flag in the FDP image itself.

The Docker footprint stays the same: one MongoDB container is replaced by a second Virtuoso
container of the same image (see the constraint below). That image is already scanned and patched,
so there is no new image to look after. The only extra cost is the second container's memory.

## Where the code stands

- Work on `feature/virtuoso-repository` (remote `origin` = `markwilkinson/FAIRDataPoint`). This is
  the branch Sextans' `fdpserv2` image is built from, by `Sextans/Security/security-patch.sh`.
- Checked 2026-12-16: it contains current `upstream/master` (`c30b3508`, "Replace HttpClient by
  RestClient (#1083)"), with 0 upstream commits missing. It was rebuilt on upstream around
  2026-12-02 (`58d58eb8`).
- Mongo types are contained. `org.springframework.data.mongodb` or `ObjectId` appears only in:
  - the 12 document classes and their repositories;
  - `MongoConfig` and `AclConfig`;
  - `ResetService` and `FactoryDefaults`;
  - `MemberService` and `MembershipPermission`;
  - the Mongock migrations.

  No controller or general service touches Mongo directly.

## What MongoDB holds today

12 Spring Data `MongoRepository` interfaces. All their query methods are derived from method names;
there is no `@Query` or aggregation anywhere.

| Repository | Holds | Query methods beyond CRUD |
|---|---|---|
| `UserRepository` | accounts, password hashes, roles | `findByUuid`, `findByEmail` |
| `ApiKeyRepository` | API tokens | `findByUserUuid`, `findByUuid`, `findByToken` |
| `MembershipRepository` | roles such as Owner and Data Provider | `findByUuid` |
| `SettingsRepository` | app title, ping, metrics, search filters, forms (one document) | `findFirstBy` |
| `MetadataSchemaRepository` | SHACL schemas, all versions | 9 (by uuid, version, latest, published, extends, previous version, imported) |
| `MetadataSchemaDraftRepository` | schema drafts | `findByUuid` |
| `ResourceDefinitionRepository` | Catalog, Dataset and other resource types, and their URL prefixes | `findByUuid`, `findByName`, `findByUrlPrefix`, by schema uuid |
| `MetadataStateRepository` | DRAFT or PUBLISHED per metadata URI | `findByUri`, `findByUriIn` |
| `SearchSavedQueryRepository` | saved searches | `findByUuid` |
| `IndexSettingsRepository` | index-mode settings (one document) | `findFirstBy` |
| `IndexEntryRepository` | index mode only: registered FDPs | 11, paged and counted by state, permit and last-retrieval time |
| `EventRepository` | index mode only: pings and retrieval events | 4, including rate-limit lookup by remote address and time |

Besides the repositories:

- **Per-resource access control lists.** Through `spring-security-acl-mongodb`
  (`MongoDBMutableAclService` plus a Mongo `BasicLookupStrategy`, in `security/acl/AclConfig.java`),
  with a cache. Spring Security's `AclPermissionEvaluator` uses this for every `hasPermission`
  check. It is the most delicate part to replace.
- **Mongock migrations.** 21 production migrations (`migration/mongodb/production`) bring the
  database to the current state: default schemas, resource definitions, settings fields, and type
  names. A development runner with fixtures (`migration/mongodb/development`) loads test data.
  Separately there are 5 RDF migrations (`migration/triplestore/production`) for the metadata store
  itself; these stay.
- **Tests.** The integration tests (`BaseIntegrationTest`, 136 test files) expect a live MongoDB at
  `localhost:27017` (`src/test/resources/application-testing.yml`). They load fixtures through the
  repositories, so they keep working if the repositories are replaced behind the same interfaces.

The data volume is small: a handful of users, memberships, schema versions, resource definitions
and settings. The only parts that grow are index entries and events, and only when the FDP runs as
an index, which Sextans Sight and Rare2FAIR do not.

## Constraint: the FDP's own data must not be in the metadata store

**Users, password hashes, API tokens and ACLs must live in a different Virtuoso instance from the
metadata, or at least somewhere the metadata connection cannot read.** Two existing features run
SPARQL that callers write against the metadata repository:

- **`POST /search/query`, open to anonymous users.** `SecurityConfig` has
  `.requestMatchers("/search**").permitAll()`. The caller supplies `prefixes`, `graphPattern` and
  `ordering`, which `SearchService` puts into `sparql/queryTemplate.sparql`. The query only returns
  `?entity ?rdfType ?title ?description`. But a caller-supplied graph pattern can still test other
  triples with `FILTER`, so it can read anything in the store one guess at a time.
- **`/search/sparql` (`SparqlProxyController`), open to any logged-in user, not only admins.** It
  runs SELECT queries, checked by `SparqlQueryValidator` only to block updates.

So if password hashes or API tokens sat in the same store, an anonymous caller could extract them.
The simplest safe layout is a second Virtuoso container, `virtuoso-app` for example. It holds only
the application data, sits on the internal back-end network, and the search and proxy code never
connects to it. A single shared instance would need a separate non-`dba` Virtuoso user for the
metadata connection, with graph-level permissions that exclude the application graphs. That is
possible but easier to get wrong, and Sight's FDP currently connects as `dba`.

## Proposed approach (a recommendation, for discussion)

**Keep the change behind the existing repository interfaces**, so upstream merges stay cheap:

1. **Replace `MongoRepository`.** Add a small fork-owned base interface with the CRUD and paging
   methods the code actually calls (`save`, `saveAll`, `findById`, `findAll`, `findAll(Pageable)`,
   `delete`, `deleteAll`, `count`). The 12 repositories extend it instead. Each keeps its derived
   method names, now implemented by hand. IDs become `String` instead of `ObjectId`; that touches
   the 16 files listed above.
2. **Store each document as JSON in Virtuoso, with its lookup fields also as triples.**
   - One named graph per collection in the application store.
   - Per document: the Jackson-serialised document as a single literal.
   - Plus one triple per field that a query method filters or sorts on, such as `uuid`, `email`,
     `token`, `uri`, `urlPrefix`, `state`, `permit` and `lastRetrievalTime`.
   - A lookup is a SPARQL query on those triples; the result's JSON is deserialised.

   Why this rather than a full RDF model of each class: an upstream change that adds a field to a
   document then needs no change in the fork, because Jackson follows the class. A full RDF mapping
   would need updating for every such field. That is the main drift risk in a long-lived fork.
   Modelling users and settings as proper RDF has semantic value, though, so this is Mark's call
   (question 1 below).
3. **ACLs: write a `MutableAclService` and `LookupStrategy` over the same store**, replacing
   `spring-security-acl-mongodb`. The model is small: object identity, owner, inheritance, and
   entries (sid, mask, granting). Keep Spring's `SpringCacheBasedAclCache` as it is. Test this the
   hardest, because a mistake here is a permission bypass.
4. **Replace Mongock with a seeding step plus a small version marker.** A fresh install needs only
   the end state of the 21 migrations: what `ResetService` and `FactoryDefaults` already build, plus
   the default schemas. Store a schema-version triple. Port any later upstream migration by hand, as
   a fork-only step.
5. **Tests on Virtuoso.** Point the testing profile at a Virtuoso container instead of Mongo; the
   fixtures load through the repositories unchanged. Add ACL tests of our own.
6. **Remove the Mongo dependencies from `pom.xml`.** Check with `mvn dependency:tree` that nothing
   Mongo-related is left, rebuild `fdpserv2`, and compare its Trivy result with the current one.

Alternative worth weighing for steps 2 and 3: Virtuoso is also a SQL database. With its JDBC driver,
Spring Security's standard `JdbcMutableAclService` could hold the ACLs, which is the canonical,
well-tested implementation. The documents could then use Spring Data JDBC. Not checked yet:
- whether Virtuoso's SQL dialect works with Spring Data JDBC and with the ACL service's
  identity queries;
- whether the JDBC driver is on Maven Central.

Doing this would add a JDBC driver dependency, but it would reuse proven ACL code.

## What changes outside this repository

The changes are in Sextans-Suite, and then mirrored to Rare2FAIR as usual.

- **Sight compose templates:** remove the `mongo` service, add the application Virtuoso on the
  back-end network, and change the FDP's configuration.
- **Sight installer:** stop generating the Mongo root password; set up the second Virtuoso's
  password and its anonymous-read lockdown.
- **READMEs.**
- **`security-patch.sh`:** stop building and scanning `mdb`. Register rows for `mdb` drop out.
- **Existing installs need a one-off data migration** of users, memberships, API keys, ACLs,
  schemas, resource definitions, settings and metadata state. Make it a separate tool, for example
  `mongoexport` JSON to the new store, so the FDP image itself carries no Mongo driver. This joins
  the existing "FDP Migration" TODO item in Sextans-Suite, which also needs rewriting for Virtuoso.

## Risks and costs

- **Fork drift.** Any upstream change to a document class, a repository method, the ACL setup, or a
  new Mongock migration needs a matching change here. The JSON-document approach limits this to new
  query methods and migrations.
- **ACL correctness** (see step 3).
- **Behaviour Mongo gives for free:** atomic single-document writes, unique lookups (email, token,
  URL prefix) and paging. Each write should be one SPARQL `DELETE/INSERT` request. Uniqueness
  (two users with the same email, for example) has to be enforced in code.
- **Virtuoso quirks already met elsewhere:**
  - `ORDER BY` on an inline expression silently sorts wrongly; bind the expression to a variable
    first.
  - The `-auth` endpoints need HTTP Digest auth.
  - Many OPTIONALs starting from an unbound subject get slow.

  See the notes listed in Mark's global CLAUDE.md, and Sextans-Suite's
  `reference_virtuoso_gsp_loading_gotchas` memory for bulk loading.

## Questions to settle first

1. **Storage model.** JSON documents with lookup triples (the recommendation above), or a full RDF
   model of users, settings and schemas, or Virtuoso SQL through JDBC?
2. **ACL store.** A custom RDF ACL service, or Spring's `JdbcMutableAclService` on Virtuoso SQL?
3. **Separate instance.** A second Virtuoso container (recommended, because of the search
   endpoints), or one instance with a restricted metadata user?
4. **Index mode** (`IndexEntry`, `Event`). Port it in the first version, or leave it for later?
   Sextans Sight and Rare2FAIR do not run the FDP as an index, but the repository beans must exist
   for the app to start.
5. **Upstream.** Should any of this be offered to the FDP team as an optional storage profile, or
   stay fork-only? Mark knows their position; this only asks whether a profile-shaped change is
   worth the extra effort to keep that door open.
