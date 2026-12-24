import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("java")
    id("org.jetbrains.kotlin.jvm") version "2.4.21"
    id("org.jetbrains.intellij.platform") version "2.19.0"
}

group = "com.jundfauz"
version = "2.6.0"

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

val localWebStormPath: String = providers.gradleProperty("webstormPath")
    .orElse("C:/Program Files/JetBrains/WebStorm 2026.1")
    .get()

dependencies {
    intellijPlatform {
        local(localWebStormPath)
        bundledPlugin("JavaScript")
        testFramework(TestFrameworkType.Platform)
    }
    testImplementation("junit:junit:4.13.2")
}

java {
    sourceCompatibility = JavaVersion.VERSION_25
    targetCompatibility = JavaVersion.VERSION_25
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_25)
    }
}

intellijPlatform {
    pluginConfiguration {
        id = "com.internal.appsscript.env"
        name = "Apps Script Environment"
        version = project.version.toString()
        description = """
            Toggle Google Apps Script JavaScript library environments per project in WebStorm.
            <ul>
              <li>One-click Enable/Disable for Apps Script environment via Status Bar widget or Tools menu.</li>
              <li>Automatically activates <code>@types/google-apps-script</code> and the ES2020 built-in types of the V8 runtime when enabled, without a tsconfig.json.</li>
              <li>Declares the name a project calls each library by (such as <code>MASTER</code>), so a library needs no <code>index.d.ts</code>.</li>
              <li>Uses the version of each library that the project's <code>appsscript.json</code> names, downloaded with Google's clasp, and lets you pick another version that exists in Apps Script. A guide helps you install clasp.</li>
              <li>Automatically sets JavaScript indentation to 2 spaces when enabled and restores original indentation settings when disabled.</li>
              <li>Import and configure custom Apps Script libraries (files/directories, Debug/Release type, Global/Project visibility, Documentation URLs).</li>
              <li>Autocomplete for constants, functions, and classes from active imported libraries with automatic top-of-file destructuring imports (<code>const { a, b } = LIBRARY</code>).</li>
              <li>Counts a global used only by another project file (such as an import <code>const { log } = LIBRARY</code>) as used, and lists those files in Find Usages.</li>
              <li>Reports library functions, constants, and classes used without an import as errors, with a quick fix to import them.</li>
              <li>Treats JSDoc unions of bare names such as <code>{MergeAll|MergeVertically}</code> as string enums: only those strings, or the values of string constants with those names, are accepted.</li>
              <li>Defines generic types WebStorm leaves open: <code>sheets.map(sheet =&gt; sheet.protectedRanges.find(...))</code> is <code>ProtectedRange[]</code> instead of <code>U[]</code>.</li>
              <li>Gives JSDoc classes that extend <code>Array</code> (<code>@extends Array&lt;T&gt;</code>, such as <code>KArray&lt;number&gt;</code>) their element type on inherited members (<code>list[0]</code>, <code>at</code>, <code>find</code>, callbacks, <code>for...of</code>), and returns the class itself from <code>slice</code>, <code>concat</code>, <code>splice</code> and the other methods that do so at run time.</li>
              <li>Accepts arrays for JSDoc-typed rest parameters that the function flattens (<code>flat</code>/<code>lazyFlat</code>), reports wrong items and unknown keys as errors, and completes object keys inside <code>map</code> callbacks passed for them.</li>
              <li>Completes object keys with the caret inside an existing key, replacing it.</li>
              <li>Shows the spreadsheet and the sheets a function opens with <code>createRequest</code> above the function, without the sheets in <code>except</code>.</li>
              <li>Type-checks Apps Script files with the TypeScript compiler bundled with WebStorm, without a tsconfig.json: wrong arguments, unknown properties, and undeclared names are errors, with types from JSDoc, Google's services, and the libraries. A strict mode is in the settings. Needs Node.js.</li>
              <li>Per-library auto-enable configuration; disabling the environment disables all managed Apps Script libraries.</li>
            </ul>
        """.trimIndent()
        ideaVersion {
            sinceBuild = "263"
            untilBuild = provider { null }
        }
    }

    buildSearchableOptions = false
}
