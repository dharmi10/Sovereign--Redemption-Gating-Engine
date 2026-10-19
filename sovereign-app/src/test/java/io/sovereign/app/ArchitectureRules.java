package io.sovereign.app;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.base.DescribedPredicate.describe;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.fields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The §10 architecture rules, enforced rather than described.
 *
 * <p>These are the tests that keep the central claim of this codebase true: all the arithmetic
 * lives in a module with no framework in it. A comment saying so would rot within a sprint; a
 * failing build does not.
 */
@DisplayName("architecture")
class ArchitectureRules {

    /** Packages whose job is persistence. SQL is allowed here and nowhere else. */
    private static final String[] REPOSITORY_PACKAGES = {
            "io.sovereign.app.eventstore..",
            "io.sovereign.app.projection.."
    };

    private static JavaClasses allClasses;
    private static JavaClasses domainClasses;

    @BeforeAll
    static void importClasses() {
        allClasses = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("io.sovereign");
        domainClasses = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("io.sovereign.domain");
    }

    @Test
    @DisplayName("the domain imports no framework: no Spring, no JDBC, no Jackson, no servlet")
    void domainIsFrameworkFree() {
        assertThat(domainClasses).as("the domain classes were actually imported").isNotEmpty();

        noClasses()
                .that().resideInAPackage("io.sovereign.domain..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "org.springframework..",
                        "java.sql..",
                        "javax.sql..",
                        "jakarta..",
                        "com.fasterxml..",
                        "org.flywaydb..",
                        "org.postgresql..",
                        "org.slf4j..")
                .because("the domain must be exercisable end to end without a container (ADR 0004)")
                .check(domainClasses);
    }

    @Test
    @DisplayName("no double or float anywhere in the domain")
    void domainHasNoFloatingPoint() {
        fields().that().areDeclaredInClassesThat().resideInAPackage("io.sovereign.domain..")
                .should().notHaveRawType(double.class)
                .andShould().notHaveRawType(float.class)
                .andShould().notHaveRawType(Double.class)
                .andShould().notHaveRawType(Float.class)
                .because("every quantity is an integer in minor units (ADR 0002)")
                .check(domainClasses);
    }

    @Test
    @DisplayName("the domain depends on neither the application nor the simulator module")
    void dependenciesPointInward() {
        noClasses()
                .that().resideInAPackage("io.sovereign.domain..")
                .should().dependOnClassesThat().resideInAnyPackage("io.sovereign.app..", "io.sovereign.sim..")
                .because("dependencies point inward, toward the domain")
                .check(allClasses);
    }

    /**
     * Stated as a rule about fields rather than about dependencies in general: a controller is
     * free to name a projection row type in a mapping method, but it may not hold a repository,
     * because a controller with its own data access has no transaction boundary of its own.
     */
    @Test
    @DisplayName("no controller holds a repository or the event store")
    void controllersDoNotInjectRepositories() {
        noFields()
                .that().areDeclaredInClassesThat().haveSimpleNameEndingWith("Controller")
                .should().haveRawType(describe("a repository or the event store",
                        resideInAnyPackage(REPOSITORY_PACKAGES)))
                .because("controllers call command handlers and query services, never repositories")
                .check(allClasses);
    }

    /**
     * SQL is confined to the repository packages. The narrower claim in §10 — that only the event
     * store writes the {@code events} table — is enforced where it has to be to mean anything: by
     * the append-only trigger and the application role's grants (ADR 0008). A unit test cannot
     * stop a future migration, and this one does not pretend to.
     */
    @Test
    @DisplayName("SQL lives only in the repository packages")
    void sqlIsConfinedToRepositories() {
        noClasses()
                .that().resideOutsideOfPackages(REPOSITORY_PACKAGES)
                .should().dependOnClassesThat().haveFullyQualifiedName(
                        "org.springframework.jdbc.core.simple.JdbcClient")
                .orShould().dependOnClassesThat().haveFullyQualifiedName(
                        "org.springframework.jdbc.core.JdbcTemplate")
                .because("a class that can reach the database can bypass the event store")
                .check(allClasses);
    }

    @Test
    @DisplayName("only the event store package names the stored event type")
    void onlyTheEventStoreReadsStoredEvents() {
        noClasses()
                .that().resideOutsideOfPackages("io.sovereign.app.eventstore..",
                        "io.sovereign.app.command..")
                .should().dependOnClassesThat().haveFullyQualifiedName(
                        "io.sovereign.app.eventstore.StoredEvent")
                .because("reading raw events is the business of the store and the folds over it")
                .check(allClasses);
    }

    @Test
    @DisplayName("the simulator never reaches the live event store")
    void simulatorRunsInMemory() {
        noClasses()
                .that().resideInAPackage("io.sovereign.sim..")
                .should().dependOnClassesThat().resideInAPackage("io.sovereign.app..")
                .because("the simulator drives the real engine in memory (ADR 0009)")
                .check(allClasses);
    }

    @Test
    @DisplayName("the domain reads no clock and no random source")
    void domainIsDeterministic() {
        noClasses()
                .that().resideInAPackage("io.sovereign.domain..")
                .should().dependOnClassesThat().haveFullyQualifiedName("java.util.Random")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.security.SecureRandom")
                .orShould().callMethod(System.class, "currentTimeMillis")
                .orShould().callMethod(System.class, "nanoTime")
                .because("business dates are inputs; a period that reads a clock cannot be replayed")
                .check(domainClasses);
    }
}
