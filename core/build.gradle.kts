import com.google.protobuf.gradle.*

plugins {
    alias(libs.plugins.protobuf)
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    // The sandbox path contract test lives in testFixtures, and the app's AndroidSandbox runs the same suite
    `java-test-fixtures`
}

kotlin {
    jvmToolchain(17)
}

val traceSchemas by configurations.creating { isTransitive = false }
val extractTraceSchemas by tasks.registering(Sync::class) {
    from({ zipTree(traceSchemas.singleFile) }) {
        include("opentelemetry/proto/common/v1/common.proto", "opentelemetry/proto/resource/v1/resource.proto",
            "opentelemetry/proto/trace/v1/trace.proto", "opentelemetry/proto/collector/trace/v1/trace_service.proto")
    }
    into(layout.buildDirectory.dir("trace-schemas"))
}
sourceSets.main { proto.srcDir(extractTraceSchemas) }
protobuf {
    protoc { artifact = "com.google.protobuf:protoc:${libs.versions.protobuf.get()}" }
    generateProtoTasks {
        all().configureEach { builtins { named("java") { option("lite") } } }
    }
}

dependencies {
    implementation(libs.protobuf.lite)
    traceSchemas(libs.otel.proto)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.commons.compress)
    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)
    // TLS 1.3 and exported keys in tests: use a TLS implementation from the same source as the Android platform, on the test classpath only
    testImplementation(libs.conscrypt.openjdk.uber)
    testFixturesImplementation(libs.junit)
}

// Resource directories cannot be listed at runtime: at build time the headers of knowledge/apps, knowledge/sites and skills are scanned and, after validation, an index resource is generated; if validation fails the build fails
val knowledgeIndex by tasks.registering(JavaExec::class) {
    val resources = file("src/main/resources")
    val out = layout.buildDirectory.dir("generated/knowledge-index")
    inputs.dir(resources.resolve("knowledge")).withPropertyName("knowledge")
    inputs.dir(resources.resolve("skills")).withPropertyName("skills")
    outputs.dir(out)
    classpath = sourceSets.main.get().output.classesDirs + configurations.runtimeClasspath.get()
    mainClass.set("com.ganguydhrubo.aira.core.learn.knowledge.KnowledgeIndex")
    argumentProviders.add(CommandLineArgumentProvider {
        listOf(resources.absolutePath, out.get().file("knowledge/index.json").asFile.absolutePath)
    })
}
sourceSets.main { resources.srcDir(knowledgeIndex) }

// The lists in the README that change (built-in knowledge, provider presets) are regenerated from their source, see ReadmeSections in testFixtures; ReadmeSectionsTest keeps both sides consistent
val updateReadme by tasks.registering(JavaExec::class) {
    group = "documentation"
    description = "Regenerates the sections between the generated markers in README.md"
    classpath = sourceSets["testFixtures"].runtimeClasspath
    mainClass.set("com.ganguydhrubo.aira.core.docs.ReadmeSections")
    args(rootProject.projectDir.absolutePath)
    outputs.upToDateWhen { false }
}

// Runs "Sign in with ChatGPT" against the real OpenAI service on the desktop (sign-in, listing models, Responses, tool calls, refreshing the token), see docs/dev/chatgpt-signin-check.md.
// A separate source set: not in core's output and not in the app
val chatgptCheck by sourceSets.creating {
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output
}
configurations[chatgptCheck.implementationConfigurationName].extendsFrom(configurations.implementation.get())
configurations[chatgptCheck.runtimeOnlyConfigurationName].extendsFrom(configurations.runtimeOnly.get())

val chatgptSignInCheck by tasks.registering(JavaExec::class) {
    group = "verification"
    description = "Runs the ChatGPT sign-in against OpenAI using the app's sign-in code; -Ptimeout=<seconds> -Pmodel=<slug> -Pkeep"
    classpath = chatgptCheck.runtimeClasspath
    mainClass.set("com.ganguydhrubo.aira.core.model.chatgpt.check.ChatGptSignInCheckKt")
    args(listOfNotNull(
        providers.gradleProperty("timeout").orNull?.let { "--timeout=$it" },
        providers.gradleProperty("model").orNull?.let { "--model=$it" },
        if (providers.gradleProperty("keep").isPresent) "--keep" else null,
    ))
    outputs.upToDateWhen { false }
}

tasks.test {
    // The cross-language CLI contract is run explicitly by cliTest; pure JVM tests do not require Python on the computer.
    exclude("**/RemoteCliContractTest*")
    // The real-gateway cross-language test is run explicitly; ordinary JVM tests do not require Go.
    exclude("**/RelayGatewayIntegrationTest*")
    // testFixtures puts core's jar ahead on the test classpath; put the directory first so tests that read resources by directory can find the files
    classpath = sourceSets.main.get().output + classpath
    // TaskSetTest reads the evaluation task set at the repository root
    inputs.dir(rootProject.file("eval")).withPropertyName("evalTasks")
    // DocsConsistencyTest and ReadmeTranslationsTest read the repository's documents (README.md at the root; the translations in each language are under docs/readme/ in docs) and compare them with the app's source; rerun them when the documents or the app source change
    inputs.files(rootProject.file("README.md"), rootProject.file("tools/sandbox/README.md")).withPropertyName("docsFiles")
    inputs.dir(rootProject.file("docs")).withPropertyName("docsDir")
    inputs.dir(rootProject.file("app/src")).withPropertyName("appSources")
    // updateReadme rewrites the README first, and the tests in the same build must read the rewritten one
    mustRunAfter(updateReadme)
    // Golden message sequences for the loop scenarios; regenerated with -PupdateSnapshots (see LoopSnapshot)
    systemProperty("aira.snapshotDir", file("src/test/resources/loop-snapshots").absolutePath)
    // Golden files for the prompt surface (system prompt, tool definitions, feedback text); also regenerated with -PupdateSnapshots (see PromptSurface)
    systemProperty("aira.promptSurfaceDir", file("src/test/resources/prompt-surface").absolutePath)
    val updateSnapshots = project.hasProperty("updateSnapshots")
    inputs.property("updateSnapshots", updateSnapshots)
    if (updateSnapshots) {
        systemProperty("aira.updateSnapshots", "true")
        outputs.upToDateWhen { false }
    }
}

val relayGatewayBinary = tasks.register<Exec>("relayGatewayBinary") {
    group = "verification"
    description = "Builds the self-hosted remote MCP gateway, for the cross-language integration tests"
    val output = layout.buildDirectory.file("relay-check/aira-relay")
    workingDir(rootProject.file("companions/relay"))
    inputs.files(fileTree(rootProject.file("companions/relay")) { include("*.go", "go.mod", "go.sum", "web/**") })
    outputs.file(output)
    environment("GOCACHE", rootProject.layout.buildDirectory.dir("go-cache").get().asFile.absolutePath)
    doFirst { output.get().asFile.parentFile.mkdirs() }
    commandLine("go", "build", "-trimpath", "-o", output.get().asFile.absolutePath, ".")
}

tasks.register<Test>("relayTest") {
    group = "verification"
    description = "A real Go gateway connects to the Kotlin phone tunnel and verifies the whole remote CLI / MCP path"
    dependsOn(relayGatewayBinary)
    inputs.file(layout.buildDirectory.file("relay-check/aira-relay")).withPropertyName("relayGatewayBinary")
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    include("**/RelayGatewayIntegrationTest*")
    systemProperty("aira.relayBinary", layout.buildDirectory.file("relay-check/aira-relay").get().asFile.absolutePath)
}

val cliContractTest by tasks.registering(Test::class) {
    group = "verification"
    description = "A real Python CLI talks to the Kotlin task API and checks that only /api/v1 is used"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.main.get().output + sourceSets.test.get().runtimeClasspath
    include("**/RemoteCliContractTest*")
    inputs.dir(rootProject.file("companions/aira/scripts"))
    systemProperty("aira.python", providers.gradleProperty("airaPython").getOrElse("python3"))
}

// Needs Python 3.10+, so it is not attached to check; run ./gradlew :core:cliTest explicitly when needed
val cliTest by tasks.registering(Exec::class) {
    group = "verification"
    description = "CLI process, fake ADB, standalone Skill and real HTTP contract tests (Python 3.10+)"
    dependsOn(cliContractTest)
    workingDir(rootProject.projectDir)
    commandLine(providers.gradleProperty("airaPython").getOrElse("python3"), "-m", "unittest", "discover", "-s", "companions/aira/tests", "-v")
}
