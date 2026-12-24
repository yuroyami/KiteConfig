package io.github.yuroyami.kiteconfig;

import com.android.build.api.dsl.ApplicationBuildType;
import com.android.build.api.dsl.ApplicationDefaultConfig;
import com.android.build.api.dsl.ApplicationExtension;
import com.android.build.api.dsl.CommonExtension;
import com.android.build.api.dsl.CompileOptions;
import com.android.build.api.dsl.LibraryDefaultConfig;
import com.android.build.api.dsl.LibraryExtension;
import com.android.build.api.variant.ApplicationAndroidComponentsExtension;
import com.android.build.api.variant.LibraryAndroidComponentsExtension;
import io.github.yuroyami.kiteconfig.core.LocaleTagsKt;
import kotlin.Triple;
import org.gradle.api.JavaVersion;
import org.gradle.api.Project;

import java.util.function.Supplier;

/**
 * Classic Android adapter compiled against the supported AGP 8.5.2 floor.
 *
 * <p>AGP 9 narrowed generic DSL return descriptors. Keeping this adapter in a
 * separately compiled source set preserves binary calls that AGP 8 implements,
 * without weakening the typed AGP 9 adapter or reflecting over mutable DSL
 * state.</p>
 *
 * <p>Values arrive as an already-resolved {@link Agp8AndroidInputs} snapshot so
 * that both AGP lines share one resolution path. The supplier is invoked inside
 * {@code finalizeDsl}, which keeps reads as lazy as they were before.</p>
 */
final class Agp8ClassicAndroidWiring {
    private Agp8ClassicAndroidWiring() { }

    static void wireApplication(Project project, Supplier<Agp8AndroidInputs> inputs) {
        ApplicationAndroidComponentsExtension components = project.getExtensions()
            .findByType(ApplicationAndroidComponentsExtension.class);
        if (components == null) return;

        String defaultNdk = defaultNdk(project.getExtensions().findByType(ApplicationExtension.class));
        components.finalizeDsl(android -> {
            Agp8AndroidInputs in = inputs.get();
            ApplicationDefaultConfig dc = android.getDefaultConfig();
            java.util.List<String> replaced = new java.util.ArrayList<>();
            if (in.applyApplicationId && in.applicationId != null) {
                observeDrift(replaced, "applicationId", dc.getApplicationId(), in.applicationId);
                dc.setApplicationId(in.applicationId);
            }
            if (in.applyVersion) {
                if (in.versionName != null) {
                    observeDrift(replaced, "versionName", dc.getVersionName(), in.versionName);
                    dc.setVersionName(in.versionName);
                }
                if (in.versionCode != null) {
                    observeDrift(replaced, "versionCode", dc.getVersionCode(), in.versionCode);
                    dc.setVersionCode(in.versionCode);
                }
            }
            if (in.applyAppName && in.appName != null) {
                observeDrift(
                    replaced, "manifestPlaceholders.appName", dc.getManifestPlaceholders().get("appName"), in.appName
                );
                dc.getManifestPlaceholders().put("appName", in.appName);
            }
            // Every debug value names build types, so a wrong name fails here even
            // when only the exact id or the icon reaches Android.
            if (in.checkDebugBuildTypes) {
                for (String name : in.debugBuildTypes) {
                    ApplicationBuildType buildType = android.getBuildTypes().findByName(name);
                    if (buildType == null) {
                        throw new IllegalArgumentException(
                            "[kiteConfig] android { debug { buildTypes } } names '" + name + "', but "
                                + project.getPath() + " declares no such build type."
                        );
                    }
                    if (in.debugApplicationIdSuffix != null) {
                        observeDrift(
                            replaced,
                            "buildTypes." + name + ".applicationIdSuffix",
                            buildType.getApplicationIdSuffix(),
                            in.debugApplicationIdSuffix
                        );
                        buildType.setApplicationIdSuffix(in.debugApplicationIdSuffix);
                    }
                    if (in.debugAppName != null) {
                        observeDrift(
                            replaced,
                            "buildTypes." + name + ".manifestPlaceholders.appName",
                            buildType.getManifestPlaceholders().get("appName"),
                            in.debugAppName
                        );
                        buildType.getManifestPlaceholders().put("appName", in.debugAppName);
                    }
                }
            }
            if (in.filterResources) {
                if (in.localeFilters.isEmpty()) {
                    throw new IllegalArgumentException(
                        "[kiteConfig] android { locales { filterResources } } needs the locale list "
                            + "before Android settles its resources, and nothing has answered yet. "
                            + "Name the languages with locales { tags = listOf(\"en\", \"fr\") }, or name "
                            + "the module that holds the Compose resources with "
                            + "modules { shared = \":shared\" }."
                    );
                }
                // AGP 8 multiplexes locale, density, ABI, and other legacy
                // resource filters in this one collection. Replace only the
                // locale subset; clearing everything would silently discard
                // an application's unrelated packaging policy.
                dc.getResourceConfigurations().removeIf(
                    LocaleTagsKt::looksLikeUnambiguousLocaleQualifier
                );
                dc.getResourceConfigurations().addAll(in.localeFilters);
            }
            if (in.applySdkLevels) {
                // Setting the level again would drop the minor level that a module can have.
                if (in.compileSdk != null && !in.compileSdk.equals(android.getCompileSdk())) {
                    observeDrift(replaced, "compileSdk", android.getCompileSdk(), in.compileSdk);
                    android.setCompileSdk(in.compileSdk);
                }
                if (in.ndk != null) {
                    if (!android.getNdkVersion().equals(defaultNdk)) {
                        observeDrift(replaced, "ndkVersion", android.getNdkVersion(), in.ndk);
                    }
                    android.setNdkVersion(in.ndk);
                }
                if (in.minSdk != null) {
                    observeDrift(replaced, "minSdk", dc.getMinSdk(), in.minSdk);
                    dc.setMinSdk(in.minSdk);
                }
                if (in.targetSdk != null) {
                    observeDrift(replaced, "targetSdk", dc.getTargetSdk(), in.targetSdk);
                    dc.setTargetSdk(in.targetSdk);
                }
            }
            applyJavaVersion(android.getCompileOptions(), in.javaVersion, replaced);
            reportDrift(project, replaced);
            java.util.List<Triple<String, Object, Object>> flavors = new java.util.ArrayList<>();
            android.getProductFlavors().forEach(flavor -> {
                String name = flavor.getName();
                if (in.applyApplicationId && in.applicationId != null) {
                    flavors.add(new Triple<>(name + ".applicationId", flavor.getApplicationId(), in.applicationId));
                }
                if (in.applyVersion && in.versionName != null) {
                    flavors.add(new Triple<>(name + ".versionName", flavor.getVersionName(), in.versionName));
                }
                if (in.applyVersion && in.versionCode != null) {
                    flavors.add(new Triple<>(name + ".versionCode", flavor.getVersionCode(), in.versionCode));
                }
            });
            WiringResilienceKt.reportFlavorValues(project, flavors);
        });

        // An exact debug identifier is a variant property: the DSL only knows suffixes.
        components.onVariants(components.selector().all(), variant -> {
            Agp8AndroidInputs in = inputs.get();
            if (in.debugApplicationId != null && in.debugBuildTypes.contains(variant.getBuildType())) {
                variant.getApplicationId().set(in.debugApplicationId);
            }
        });
    }

    static void wireLibrary(Project project, Supplier<Agp8AndroidInputs> inputs) {
        LibraryAndroidComponentsExtension components = project.getExtensions()
            .findByType(LibraryAndroidComponentsExtension.class);
        if (components == null) return;

        String defaultNdk = defaultNdk(project.getExtensions().findByType(LibraryExtension.class));
        components.finalizeDsl(android -> {
            Agp8AndroidInputs in = inputs.get();
            LibraryDefaultConfig dc = android.getDefaultConfig();
            java.util.List<String> replaced = new java.util.ArrayList<>();
            if (in.applySdkLevels) {
                // Setting the level again would drop the minor level that a module can have.
                if (in.compileSdk != null && !in.compileSdk.equals(android.getCompileSdk())) {
                    observeDrift(replaced, "compileSdk", android.getCompileSdk(), in.compileSdk);
                    android.setCompileSdk(in.compileSdk);
                }
                if (in.ndk != null) {
                    if (!android.getNdkVersion().equals(defaultNdk)) {
                        observeDrift(replaced, "ndkVersion", android.getNdkVersion(), in.ndk);
                    }
                    android.setNdkVersion(in.ndk);
                }
                if (in.minSdk != null) {
                    observeDrift(replaced, "minSdk", dc.getMinSdk(), in.minSdk);
                    dc.setMinSdk(in.minSdk);
                }
                // Library modules have no targetSdk (AGP removed it).
            }
            applyJavaVersion(android.getCompileOptions(), in.javaVersion, replaced);
            reportDrift(project, replaced);
        });
    }

    /** Same line as the Kotlin ConfigDriftLog; keep the wording in sync. */
    private static void observeDrift(
        java.util.List<String> replaced,
        String dslName,
        Object declared,
        Object applied
    ) {
        if (declared != null && !declared.equals(applied)) {
            replaced.add(dslName + " " + declared + " -> " + applied);
        }
    }

    private static void reportDrift(Project project, java.util.List<String> replaced) {
        if (replaced.isEmpty()) return;
        project.getLogger().warn(
            "[kiteConfig] " + project.getPath()
                + " declares values the single source of truth replaces: "
                + String.join(", ", replaced)
                + ". Delete these module declarations; the kiteConfig { } block owns them."
        );
    }

    /** The Android plugin sets an NDK version of its own, which is no declaration. */
    private static String defaultNdk(CommonExtension<?, ?, ?, ?, ?, ?> android) {
        return android == null ? null : android.getNdkVersion();
    }

    private static void applyJavaVersion(
        CompileOptions options,
        Integer javaVersion,
        java.util.List<String> replaced
    ) {
        if (javaVersion == null) return;
        JavaVersion resolved = JavaVersion.toVersion(javaVersion);
        for (String name : new String[] {"sourceCompatibility", "targetCompatibility"}) {
            observeDrift(
                replaced, "compileOptions." + name, WiringResilienceKt.declaredJavaLevel(options, name), resolved
            );
        }
        options.setSourceCompatibility(resolved);
        options.setTargetCompatibility(resolved);
    }
}
