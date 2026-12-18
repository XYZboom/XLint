package com.github.tnoalex.parser

import com.github.tnoalex.specs.KotlinCompilerSpec
import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.pom.PomModel
import com.intellij.pom.tree.TreeAspect
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiNameHelper
import io.github.xyzboom.xlint.compiler.ICompilerEnvContext
import org.jetbrains.annotations.Nullable
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.projectStructure.KaSourceModule
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.standalone.StandaloneAnalysisAPISession
import org.jetbrains.kotlin.analysis.api.standalone.buildStandaloneAnalysisAPISession
import org.jetbrains.kotlin.analysis.project.structure.builder.buildKtLibraryModule
import org.jetbrains.kotlin.analysis.project.structure.builder.buildKtSdkModule
import org.jetbrains.kotlin.analysis.project.structure.builder.buildKtSourceModule
import org.jetbrains.kotlin.config.ApiVersion
import org.jetbrains.kotlin.config.JvmTarget
import org.jetbrains.kotlin.config.LanguageVersion
import org.jetbrains.kotlin.config.LanguageVersionSettingsImpl
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms
import org.jetbrains.kotlin.psi.KtFile
import java.nio.file.Path

class StandaloneCompilerEnvironmentContext(
    compilerSpec: KotlinCompilerSpec,
    private val additionalSourceRoots: List<Path> = emptyList(),
) : AutoCloseable, ICompilerEnvContext {
    private val disposable: Disposable = Disposer.newDisposable()

    override val classpath: List<Path> = compilerSpec.classpath
    private val sourceModule: KaSourceModule
    private val session: StandaloneAnalysisAPISession

    val module get() = sourceModule
    val project: Project

    val allSourceFiles: List<PsiFile> by lazy {
        session.modulesWithFiles.values.flatten()
    }

    override fun runAnalyze(action: KaSession.() -> Unit) {
        analyze(module, action)
    }

    override val ktSourceFiles: List<KtFile> by lazy {
        allSourceFiles.filterIsInstance<KtFile>()
    }

    override val javaSourceFiles: List<PsiJavaFile> by lazy {
        allSourceFiles.filterIsInstance<PsiJavaFile>()
    }

    init {
        var createdSourceModule: KaSourceModule? = null
        session = buildStandaloneAnalysisAPISession(disposable) {
            this@StandaloneCompilerEnvironmentContext.project = project
            // Required for autocorrect/PSI mutation support during Java PSI resolution.
            registerProjectService(TreeAspect::class.java)
            registerProjectService(PomModel::class.java, MyPomModel(project))
            val psiNameHelper = Class.forName("com.intellij.psi.impl.PsiNameHelperImpl")
                .getConstructor(Project::class.java)
                .newInstance(project) as PsiNameHelper
            registerProjectService(PsiNameHelper::class.java, psiNameHelper)

            buildKtModuleProvider {
                val jvmTarget = JvmTarget.fromString(compilerSpec.jvmTarget) ?: JvmTarget.DEFAULT
                val targetPlatform = JvmPlatforms.jvmPlatformByTargetVersion(jvmTarget)
                platform = targetPlatform

                val jdk = addModule(
                    buildKtSdkModule {
                        libraryName = "jdk"
                        platform = targetPlatform
                        addBinaryRootsFromJdkHome(compilerSpec.jdkHome, isJre = false)
                    }
                )

                val dependencies = addModule(
                    buildKtLibraryModule {
                        libraryName = "classpath"
                        platform = targetPlatform
                        addBinaryRoots(compilerSpec.classpath.filter { it.toFile().exists() })
                    }
                )

                val stdlibPath = compilerSpec.kotlinStdLibPath.takeIf { it.toFile().exists() } ?: findStdlib()
                val stdlib = stdlibPath?.let { path ->
                    addModule(
                        buildKtLibraryModule {
                            libraryName = "kotlin-stdlib"
                            platform = targetPlatform
                            addBinaryRoot(path)
                        }
                    )
                }

                val jetbrainsAnnotations = findJetbrainsAnno()?.let { path ->
                    addModule(
                        buildKtLibraryModule {
                            libraryName = "jetbrains-annotations"
                            platform = targetPlatform
                            addBinaryRoot(path)
                        }
                    )
                }

                createdSourceModule = addModule(
                    buildKtSourceModule {
                        moduleName = "source"
                        platform = targetPlatform
                        addSourceRoot(compilerSpec.srcPath)
                        additionalSourceRoots.forEach { addSourceRoot(it) }
                        addRegularDependency(jdk)
                        addRegularDependency(dependencies)
                        stdlib?.let { addRegularDependency(it) }
                        jetbrainsAnnotations?.let { addRegularDependency(it) }
                        languageVersionSettings = languageVersionSettingsFor(compilerSpec)
                    }
                )
            }
        }
        sourceModule = createdSourceModule ?: error("Source module was not created")
        registerJavaPsiExtensionPoints()
    }

    override fun close() {
        Disposer.dispose(disposable)
    }
}

private fun languageVersionSettingsFor(compilerSpec: KotlinCompilerSpec): LanguageVersionSettingsImpl {
    val languageVersion = LanguageVersion.fromVersionString(compilerSpec.languageVersion)
        ?: LanguageVersion.LATEST_STABLE
    val apiVersion = ApiVersion.parse(compilerSpec.apiVersion)
        ?: ApiVersion.createByLanguageVersion(languageVersion)
    return LanguageVersionSettingsImpl(languageVersion, apiVersion)
}

fun registerJavaPsiExtensionPoints() {
    val customExceptionHandler = Class.forName("com.intellij.codeInsight.CustomExceptionHandler")
    val extensionPointName = Class.forName("com.intellij.openapi.extensions.ExtensionPointName")
    Class.forName("com.intellij.core.CoreApplicationEnvironment")
        .getMethod("registerApplicationExtensionPoint", extensionPointName, Class::class.java)
        .invoke(
            null,
            customExceptionHandler.getField("KEY").get(null),
            customExceptionHandler,
        )
}

fun findStdlib(): Path? {
    return Pair::class.java.protectionDomain?.codeSource?.location?.toURI()?.let { Path.of(it) }
}

fun findJetbrainsAnno(): Path? {
    return Nullable::class.java.protectionDomain?.codeSource?.location?.toURI()?.let { Path.of(it) }
}
