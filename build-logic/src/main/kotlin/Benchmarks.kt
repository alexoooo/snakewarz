import org.gradle.api.Project
import org.gradle.api.tasks.testing.Test
import org.gradle.kotlin.dsl.named
import org.gradle.kotlin.dsl.register
import org.gradle.language.base.plugins.LifecycleBasePlugin
import org.jetbrains.kotlin.gradle.targets.js.dsl.KotlinWasmJsTargetDsl

/**
 * The classes that read a clock, told apart from the suite by name.
 *
 * A benchmark shares its module's test source set, because it needs the same fixtures and the same
 * `internal` access, but a figure taken beside a compile is a figure about the compile. So the
 * ordinary test tasks leave these out, which keeps `build` from failing on a busy machine, and a
 * task of their own runs nothing else.
 *
 * The trailing `.*` is what makes it work in a browser: Gradle will match a bare class name, but the
 * Karma runner only ever matches a whole `class.method`, and says nothing when a filter matches none.
 */
private const val BENCHMARK_CLASSES = "*Benchmark.*"

/** Takes the benchmarks out of `jvmTest` and gives them `jvmBenchmark`, which `check` does not run. */
fun Project.registerJvmBenchmark() {
    val jvmTest = tasks.named<Test>("jvmTest") {
        filter.excludeTestsMatching(BENCHMARK_CLASSES)
    }

    tasks.register<Test>("jvmBenchmark") {
        group = LifecycleBasePlugin.VERIFICATION_GROUP
        description = "Runs the benchmarks on the JVM and prints what they measured."

        testClassesDirs = files(jvmTest.map { it.testClassesDirs })
        classpath = files(jvmTest.map { it.classpath })
        javaLauncher.set(jvmTest.flatMap { it.javaLauncher })

        filter.includeTestsMatching(BENCHMARK_CLASSES)
        filter.isFailOnNoMatchingTests = false

        // The printed figures are the result, and a cached one was taken on some other day.
        testLogging.showStandardStreams = true
        outputs.upToDateWhen { false }
        outputs.cacheIf { false }

        mustRunAfter(jvmTest)
    }
}

/**
 * Takes the benchmarks out of `wasmJsBrowserTest` and gives them `wasmJsBrowserBenchmarkTest`.
 *
 * The plugin names that task after the test run, and does not add it to `allTests`.
 */
fun KotlinWasmJsTargetDsl.registerBrowserBenchmark() {
    browser {
        testTask {
            filter.excludeTestsMatching(BENCHMARK_CLASSES)
        }
        testRuns.create("benchmark") {
            executionTask.configure {
                filter.includeTestsMatching(BENCHMARK_CLASSES)
                filter.isFailOnNoMatchingTests = false
                testLogging.showStandardStreams = true
                outputs.upToDateWhen { false }
                outputs.cacheIf { false }
                mustRunAfter("wasmJsBrowserTest")
            }
        }
    }
}
