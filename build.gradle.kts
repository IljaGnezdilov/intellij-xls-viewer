import org.gradle.api.tasks.JavaExec
import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.intellij.platform.gradle.tasks.VerifyPluginTask
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    id("java")
    id("org.jetbrains.kotlin.jvm") version "2.4.21"
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = "org.cprime"
version = "1.4.0"

/**
 * IDE used to compile against. The release artifact is built against the oldest supported
 * IDE (2025.2, build 252) so that one jar works on 2025.2 through 2026.3 and newer:
 *
 *   gradlew clean build buildPlugin
 *
 * The download of that distribution is handled by the IntelliJ Platform Gradle Plugin.
 * `-PtargetIde=local` builds against the locally installed IDE selected by `-PidePath`
 * instead, which is handy for day-to-day development against the current release.
 */
val targetIde: String = providers.gradleProperty("targetIde").getOrElse("2025.2")

/**
 * IntelliJ IDEA Community is not published for 2025.3 and newer; those releases ship as the
 * unified "IntelliJ IDEA" product.
 */
fun communityAvailable(version: String): Boolean {
    val major = version.substringBefore('.').toIntOrNull() ?: return false
    val minor = version.substringAfter('.', "0").substringBefore('.').toIntOrNull() ?: 0
    return major < 2025 || (major == 2025 && minor <= 2)
}

val idePath: String = providers.gradleProperty("idePath").getOrElse(
    "D:/Program Files/JetBrains/Toolbox2/IntelliJ IDEA Community Edition",
)

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    intellijPlatform {
        // Build against the oldest supported IDE, not the local one: APIs present in that build
        // are guaranteed to exist in every newer build in range. Use -PtargetIde=local to compile
        // against the locally installed IDE instead.
        if (targetIde == "local") {
            local(idePath)
        } else if (communityAvailable(targetIde)) {
            create(IntelliJPlatformType.IntellijIdeaCommunity, targetIde)
        } else {
            // Newer releases ship as the unified "IntelliJ IDEA" product.
            create(IntelliJPlatformType.IntellijIdea, targetIde)
        }
        testFramework(TestFrameworkType.Platform)
    }

    implementation("org.apache.poi:poi:5.5.1")
    // OOXML (.xlsx): XSSF workbooks, styles, shared strings and the OPC package.
    implementation("org.apache.poi:poi-ooxml:5.5.1")

    testImplementation(kotlin("test"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testRuntimeOnly("org.junit.vintage:junit-vintage-engine:5.11.4")
}

kotlin {
    // JDK 25 compiles the code; the class files must stay at 21. IntelliJ 2025.2-2026.1 run on
    // JBR 21, so a 25 target would fail there with UnsupportedClassVersionError. 2026.2+ is the
    // first platform on Java 25, and 21 bytecode runs there as well.
    jvmToolchain(25)
}

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

intellijPlatform {
    // The plugin has a settings page, so the Gradle plugin derives "searchable options are needed"
    // from `plugin.xml` and arms `buildSearchableOptions` plus the jar tasks. The index is not worth
    // a headless IDE run in this project (see AGENTS.md), and turning the feature off at the
    // extension level also skips `prepareJarSearchableOptions`, which otherwise fails on its
    // `@InputDirectory` - the output of the disabled task - as soon as `plugin.xml` has a
    // configurable.
    buildSearchableOptions.set(false)

    pluginConfiguration {
        id = "org.cprime.xlsviewer"
        name = "XLS Viewer"
        // `version` defaults to the project version above; keep it defined in one place only.

        // The first sentence is what the Marketplace search card shows (about 40 characters),
        // so it must stay short and start with the value proposition.
        description = """
            <p>XLS/XLSX viewer, editor, diff and merge.</p>
            <p>Open Excel workbooks (<code>.xls</code>, Excel 97-2003, and <code>.xlsx</code>) right in the IDE and see
            them the way Excel draws them: fonts, fills, borders, alignment, text wrapping, merged cells, frozen panes,
            row heights, column widths, number formats, theme colors and colored sheet tabs.</p>
            <ul>
              <li>Sheet switching with Excel-like tabs, <code>Ctrl+PgUp</code> / <code>Ctrl+PgDn</code> and hidden sheets</li>
              <li>copy a range with its formatting into another workbook or into Excel, LibreOffice and
              Google Sheets and back; <code>Ctrl+Shift+V</code> pastes values only, <code>Ctrl+Alt+V</code>
              formatting only</li>
              <li>Zoom 50-300%, gridlines toggle, IDE theme aware colors</li>
              <li>Formula results are shown, the formula itself is available in a tooltip</li>
            </ul>
            <p><b>Lightweight editing</b> for writable workbooks:</p>
            <ul>
              <li>double-click, <code>F2</code> or start typing to edit a cell value; numbers, dates and
              <code>TRUE</code>/<code>FALSE</code> are recognised; <code>Delete</code> clears a cell</li>
              <li>insert and delete rows and columns from the header or grid context menu</li>
              <li>freeze and unfreeze panes from the cell context menu; undo restores the previous freeze</li>
              <li>rename a worksheet by double-clicking its tab, add one with the <code>+</code> tab,
              delete one from the tab menu; undo restores all of them</li>
              <li><code>Ctrl+S</code> / Save All, Undo and Redo; changes are written to the same file</li>
              <li>saving rewrites the workbook with Apache POI, so unsupported Excel features may be lost;
              keep the file in version control or make a backup</li>
            </ul>
            <p><b>Workbook diff</b> is picked up automatically for Show Diff, Compare with Local and Diff in Commit:</p>
            <ul>
              <li>side-by-side before/after panes with synchronized scrolling</li>
              <li>change markers on sheets, rows and columns; changed cells are outlined; added and deleted
              rows and columns are shown as hatched placeholders</li>
              <li>"Only changes" mode collapses unchanged rows and columns and marks skipped ranges with dashed gaps</li>
              <li>revert a changed cell, row, column or whole worksheet from the context menu, straight
              into the working copy</li>
              <li><code>Alt+Arrow</code> and <code>F7</code> / <code>Shift+F7</code> navigation between changes</li>
              <li>an <code>.xls</code> revision can be compared with an <code>.xlsx</code> one</li>
            </ul>
            <p><b>Workbook merge</b> resolves a Git conflict in an <code>.xls</code> or <code>.xlsx</code>
            file cell by cell; the same window works without version control:</p>
            <ul>
              <li>the common ancestor, your changes and their changes side by side above the merged
              result, with a shared selection and scroll position; a merge without an ancestor shows
              two source panes</li>
              <li>a cell both sides changed differently is a conflict - one tint and a thick outline -
              resolved per cell or block, or with "All ours" / "All theirs"; <code>&#8249;</code> /
              <code>&#8250;</code> walk the conflicts, and the sheet tabs mark inserted, deleted,
              changed and renamed worksheets</li>
              <li><b>Tools | Merge Workbooks&#8230;</b> merges three files outside version control and
              writes the result in place</li>
              <li>your file stays the base: values and number formats cross over, while fonts, fills,
              borders, widths and merged regions stay yours; nothing is written before Apply and
              unsaved edits are never lost</li>
              <li>one switch in Settings | Tools | XLS Viewer turns the merge off</li>
            </ul>
            <p>Requires IntelliJ IDEA 2025.2 or newer.
            Source code and issue tracker: <a href="https://github.com/IljaGnezdilov/intellij-xls-viewer">GitHub</a>.
            Licensed under MIT.</p>
        """.trimIndent()

        changeNotes = """
            <ul>
              <li><b>Text search in the workbook viewer</b>: <code>Ctrl+F</code>
              (<code>&#8984;F</code> on macOS, following the IDE keymap) opens the search bar.
              Search runs as you type over the displayed cell text - formatted numbers and dates,
              booleans and cached formula results - with match highlighting, a match counter, and
              optional whole-workbook search including hidden sheets and match case.</li>
              <li><b>Search navigation</b>: <code>Enter</code> / <code>Down</code> and
              <code>Shift+Enter</code> / <code>Up</code> (or <code>F3</code> / <code>Shift+F3</code>)
              walk the matches; large workbooks are searched in the background with progress and
              cancel; edits, undo/redo, paste and save keep the matches up to date.</li>
              <li><b>Go to cell</b>: <code>Ctrl+G</code> (<code>&#8984;L</code> on macOS; the
              <code>GotoLine</code> action from the IDE keymap) opens an address field prefilled with
              the active cell. Enter addresses like <code>[Sheet]B5</code>, <code>[2]C</code>,
              <code>["6"]A1</code> or a bare <code>B8</code>; sheet names and column letters typed in
              the wrong keyboard layout are recognized too, including Cyrillic, and out-of-range
              coordinates clamp to the last cell.</li>
              <li>Scrolling to the end of a merge preview now reaches the last row and column in
              every pane.</li>
              <li>Search and go to cell work in the workbook viewer only; the diff and merge views
              stay non-editable and unchanged.</li>
              <li>Requires IntelliJ IDEA 2025.2 or newer.</li>
            </ul>
        """.trimIndent()

        vendor {
            name = "c-prime"
            url = "https://c-prime.org"
            email = "ilja_gnezdilov@mail.ru"
        }

        ideaVersion {
            sinceBuild = "252"
        }
    }

    publishing {
        // Token comes from -PintellijPlatformPublishingToken=... or an environment variable and is
        // never stored in the repository.
        token = providers.gradleProperty("intellijPlatformPublishingToken")
    }

    pluginVerification {
        // Check both ends of the supported range plus the current release. The compile target is
        // 2025.2, so verifying it proves the artifact is binary compatible with the minimum.
        ides {
            create(IntelliJPlatformType.IntellijIdeaCommunity, "2025.2")
            create(IntelliJPlatformType.IntellijIdea, "2026.2")
            create(IntelliJPlatformType.IntellijIdea, "2026.3")
        }

        // Fail on internal and deprecated API usages as well: the Marketplace review rejects the
        // former, so a regression must break the build instead of silently passing.
        failureLevel = listOf(
            VerifyPluginTask.FailureLevel.INTERNAL_API_USAGES,
            VerifyPluginTask.FailureLevel.DEPRECATED_API_USAGES,
            VerifyPluginTask.FailureLevel.COMPATIBILITY_PROBLEMS,
            VerifyPluginTask.FailureLevel.MISSING_DEPENDENCIES,
            VerifyPluginTask.FailureLevel.INVALID_PLUGIN,
            VerifyPluginTask.FailureLevel.PLUGIN_STRUCTURE_WARNINGS,
        )
    }
}

tasks {
    matching { it.name == "buildSearchableOptions" }.configureEach {
        enabled = false
    }

    register<JavaExec>("generateSamples") {
        group = "verification"
        description = "Generates demo .xls and .xlsx workbooks in build/samples"
        dependsOn("testClasses")
        classpath = sourceSets["test"].runtimeClasspath
        mainClass.set("org.cprime.xlsviewer.tools.SampleWorkbookKt")
        args("build/samples")
    }

    matching { it.name == "runIde" }.configureEach {
        val sample = providers.gradleProperty("sample").orNull
        if (this is JavaExec && !sample.isNullOrBlank()) {
            args(File(projectDir, sample).absolutePath)
        }
    }

    test {
        useJUnitPlatform()
        testLogging {
            events("failed", "skipped")
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }
    }

    compileKotlin {
        compilerOptions {
            freeCompilerArgs.add("-Xjsr305=strict")
            jvmTarget.set(JvmTarget.JVM_21)
            // 2025.2 bundles Kotlin stdlib 2.1.20 and the stdlib is not packaged with the plugin.
            // Pinning the language/API level keeps the compiler from emitting calls to newer stdlib
            // declarations that would only fail at runtime on the oldest supported IDE.
            languageVersion.set(KotlinVersion.KOTLIN_2_1)
            apiVersion.set(KotlinVersion.KOTLIN_2_1)
        }
    }

    compileTestKotlin {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_21)
            languageVersion.set(KotlinVersion.KOTLIN_2_1)
            apiVersion.set(KotlinVersion.KOTLIN_2_1)
        }
    }
}

