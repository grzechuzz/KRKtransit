package pl.krktransit.journeyplanner;

import static com.tngtech.archunit.base.DescribedPredicate.not;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ArchitectureTest {
    private static final String PRODUCTION_PACKAGE = "pl.krktransit.journeyplanner";
    private static final JavaClasses PRODUCTION = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS).importPackages(PRODUCTION_PACKAGE);

    @ParameterizedTest
    @ValueSource(strings = {"domain", "application", "adapter.inbound.grpc", "adapter.outbound.schedule",
            "adapter.outbound.raptor", "bootstrap"})
    void everyLayerAndAdapterHasClasses(String layer) {
        String prefix = PRODUCTION_PACKAGE + "." + layer + ".";
        assertThat(PRODUCTION.stream().filter(type -> (type.getPackageName() + ".").startsWith(prefix))).isNotEmpty();
    }

    @Test
    void domainAndApplicationAreFrameworkFree() {
        classes().that().resideInAPackage("..domain..").should().onlyDependOnClassesThat()
                .resideInAnyPackage("java..", "..domain..").check(PRODUCTION);
        classes().that().resideInAPackage("..application..").should().onlyDependOnClassesThat()
                .resideInAnyPackage("java..", "..domain..", "..application..").check(PRODUCTION);
    }

    @Test
    void adaptersDependOnNeitherEachOtherNorBootstrap() {
        noClasses().that().resideInAPackage("..adapter..").should().dependOnClassesThat()
                .resideInAPackage("..bootstrap..").check(PRODUCTION);
        slices().matching("pl.krktransit.journeyplanner.adapter.(*).(*)..").should().notDependOnEachOther()
                .check(PRODUCTION);
    }

    @Test
    void noOtherServiceIsADependency() {
        noClasses().should().dependOnClassesThat().resideInAnyPackage("pl.krktransit.stopevents..",
                "pl.krktransit.livevehicles..", "pl.krktransit.realtime..", "pl.krktransit.publicapi..",
                "pl.krktransit.prediction..").check(PRODUCTION);
        noClasses().should().dependOnClassesThat(resideInAPackage("pl.krktransit.schedule..")
                .and(not(resideInAPackage("pl.krktransit.schedule.contracts..")))).check(PRODUCTION);
    }

    @Test
    void routingLibraryStaysInsideItsAdapter() {
        noClasses().that().resideOutsideOfPackage("..adapter.outbound.raptor..").should().dependOnClassesThat()
                .resideInAPackage("org.naviqore..").check(PRODUCTION);
    }

    @Test
    void generatedContractsStayInsideTheirAdapters() {
        noClasses().that().resideOutsideOfPackage("..adapter.outbound.schedule..").should().dependOnClassesThat()
                .resideInAPackage("pl.krktransit.schedule.contracts..").check(PRODUCTION);
        noClasses().that().resideOutsideOfPackages("..adapter.inbound.grpc..", "..contracts..")
                .should().dependOnClassesThat().resideInAPackage("pl.krktransit.journeyplanner.contracts..")
                .check(PRODUCTION);
    }
}
