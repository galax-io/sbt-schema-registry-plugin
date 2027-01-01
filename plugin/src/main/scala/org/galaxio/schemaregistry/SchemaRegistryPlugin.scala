package org.galaxio.schemaregistry

import sbt.*
import sbt.Keys.*

import scala.concurrent.duration.*

/** The sbt keys of the plugin. */
object SchemaRegistryPlugin extends AutoPlugin {
  override def trigger: PluginTrigger = allRequirements

  object autoImport {
    type RegistrySubject = org.galaxio.schemaregistry.RegistrySubject
    val RegistrySubject: org.galaxio.schemaregistry.RegistrySubject.type = org.galaxio.schemaregistry.RegistrySubject
    type SchemaRegistryAuth = org.galaxio.schemaregistry.SchemaRegistryAuth
    val SchemaRegistryAuth: org.galaxio.schemaregistry.SchemaRegistryAuth.type = org.galaxio.schemaregistry.SchemaRegistryAuth
    type CompatibilityLevel = org.galaxio.schemaregistry.CompatibilityLevel
    val CompatibilityLevel: org.galaxio.schemaregistry.CompatibilityLevel.type = org.galaxio.schemaregistry.CompatibilityLevel
    type SchemaKind = org.galaxio.schemaregistry.SchemaKind
    val SchemaKind: org.galaxio.schemaregistry.SchemaKind.type = org.galaxio.schemaregistry.SchemaKind
    type SchemaReference = org.galaxio.schemaregistry.SchemaReference
    val SchemaReference: org.galaxio.schemaregistry.SchemaReference.type = org.galaxio.schemaregistry.SchemaReference
    type SchemaRegistration = org.galaxio.schemaregistry.SchemaRegistration
    val SchemaRegistration: org.galaxio.schemaregistry.SchemaRegistration.type = org.galaxio.schemaregistry.SchemaRegistration

    val schemaRegistryUrls: SettingKey[Seq[String]]                               = settingKey("The addresses of the Schema Registry")
    val schemaRegistrySubjects: SettingKey[Seq[RegistrySubject]]                  = settingKey("The schemas to download")
    val schemaRegistryTargetFolder: SettingKey[File]                              = settingKey("The folder the schema files are written to")
    val schemaRegistryCleanup: SettingKey[Boolean]                                =
      settingKey("Removes the files the plugin wrote for schemas that are no longer needed")
    val schemaRegistryTimeout: SettingKey[FiniteDuration]                         =
      settingKey("How long one request may take, with its retries")
    val schemaRegistryAuth: SettingKey[Option[SchemaRegistryAuth]]                = settingKey("How to authenticate to the registry")
    val schemaRegistryProperties: SettingKey[Map[String, String]]                 = settingKey("Settings of the Confluent client")
    val schemaRegistryParallelism: SettingKey[Int]                                = settingKey("How many schemas are read at once")
    val schemaRegistryRetries: SettingKey[Int]                                    = settingKey("How often a passing failure is tried again")
    val schemaRegistryDownload: TaskKey[Unit]                                     = taskKey("Downloads the schemas and their references")
    val schemaRegistrySchemaFiles: TaskKey[Seq[File]]                             = taskKey("The schema files, downloading the missing ones")
    val schemaRegistryRegistrations: SettingKey[Seq[SchemaRegistration]]          = settingKey("The schemas to publish")
    val schemaRegistryNormalize: SettingKey[Boolean]                              =
      settingKey("Lets the registry normalize the schemas it is given, unless a registration says otherwise")
    val schemaRegistryRegister: TaskKey[Unit]                                     =
      taskKey("Registers the schemas, each after the ones it refers to")
    val schemaRegistryTestCompatibility: TaskKey[Unit]                            =
      taskKey("Checks the schemas against the versions the registry holds, and writes nothing")
    val schemaRegistryValidate: TaskKey[Unit]                                     =
      taskKey("Parses the schemas; the registry is read only for references that have a version")
    val schemaRegistrySubjectFilter: SettingKey[Option[String]]                   =
      settingKey("Lists only the subjects whose name holds this, in any case")
    val schemaRegistryListSubjects: TaskKey[Unit]                                 =
      taskKey("Lists the subjects with their versions and compatibility levels")
    val schemaRegistryCompatibility: SettingKey[Map[String, CompatibilityLevel]]  =
      settingKey("The compatibility level of each of these subjects")
    val schemaRegistryGlobalCompatibility: SettingKey[Option[CompatibilityLevel]] =
      settingKey("The compatibility level of the registry, or of the context of its address")
    val schemaRegistrySetCompatibility: TaskKey[Unit]                             =
      taskKey("Writes the compatibility levels of the build to the registry")
    val schemaRegistryDelete: InputKey[Unit]                                      =
      inputKey("Deletes a subject or one version of it: <subject> [<version>] [--permanent]")
  }

  import autoImport.*

  private val schemaRegistryAsked: SettingKey[DownloadConfig]    = settingKey("What a configuration asks the registry for")
  private val schemaRegistryPublished: SettingKey[PublishConfig] = settingKey("What a configuration publishes")

  override lazy val projectSettings: Seq[Setting[?]] = Seq(
    schemaRegistryUrls                := Seq("http://localhost:8081"),
    schemaRegistrySubjects            := Seq.empty,
    schemaRegistryTargetFolder        := target.value / "schemas",
    schemaRegistryCleanup             := false,
    schemaRegistryTimeout             := 60.seconds,
    schemaRegistryAuth                := None,
    schemaRegistryProperties          := Map.empty,
    schemaRegistryParallelism         := 4,
    schemaRegistryRetries             := 3,
    schemaRegistrySchemaFiles         := Def.uncached((Compile / schemaRegistrySchemaFiles).value),
    schemaRegistryDownload            := Def.uncached((Compile / schemaRegistryDownload).value),
    schemaRegistryRegistrations       := Seq.empty,
    schemaRegistryNormalize           := false,
    schemaRegistryRegister            := Def.uncached((Compile / schemaRegistryRegister).value),
    schemaRegistryTestCompatibility   := Def.uncached((Compile / schemaRegistryTestCompatibility).value),
    schemaRegistryValidate            := Def.uncached((Compile / schemaRegistryValidate).value),
    schemaRegistrySubjectFilter       := None,
    schemaRegistryListSubjects        := Def.uncached((Compile / schemaRegistryListSubjects).value),
    schemaRegistryCompatibility       := Map.empty,
    schemaRegistryGlobalCompatibility := Option.empty,
    schemaRegistrySetCompatibility    := Def.uncached((Compile / schemaRegistrySetCompatibility).value),
    schemaRegistryDelete              := (Compile / schemaRegistryDelete).evaluated,
    schemaRegistryDelete / aggregate  := false,
  ) ++ inConfig(Compile)(mainSettings) ++ inConfig(Test)(testSettings)

  private def mainSettings: Seq[Setting[?]] = Seq(
    asked,
    schemaRegistrySchemaFiles := Def.uncached(files(schemaRegistryAsked.value, streams.value.log)),
    download,
    published,
    register,
    testCompatibility,
    validate,
    listSubjects,
    setCompatibility,
    delete,
  )

  /** The tests take the settings of the project, not those that sbt would hand down from `Compile`. */
  private def testSettings: Seq[Setting[?]] = Seq(
    ofProject(schemaRegistryUrls),
    ofProject(schemaRegistrySubjects),
    ofProject(schemaRegistryCleanup),
    ofProject(schemaRegistryTimeout),
    ofProject(schemaRegistryAuth),
    ofProject(schemaRegistryProperties),
    ofProject(schemaRegistryParallelism),
    ofProject(schemaRegistryRetries),
    ofProject(schemaRegistryRegistrations),
    ofProject(schemaRegistryNormalize),
    ofProject(schemaRegistrySubjectFilter),
    ofProject(schemaRegistryCompatibility),
    ofProject(schemaRegistryGlobalCompatibility),
    schemaRegistryTargetFolder := Download
      .testsFolder(
        (ThisProject / Zero / schemaRegistryTargetFolder).value.toPath,
        ((ThisProject / Zero / target).value / "schemas").toPath,
        (target.value / "test-schemas").toPath,
      )
      .toFile,
    asked,
    schemaRegistrySchemaFiles  := Def.uncached(Def.taskDyn {
      val tests = schemaRegistryAsked.value
      Download.beside((Compile / schemaRegistryAsked).value, tests) match {
        case Left(error)        => failed(error.message)
        case Right(Beside.Main) => Def.task(Def.uncached((Compile / schemaRegistrySchemaFiles).value))
        case Right(Beside.Own)  => Def.task(Def.uncached(files(tests, streams.value.log)))
      }
    }.value),
    download,
    published,
    register,
    testCompatibility,
    validate,
    listSubjects,
    setCompatibility,
    delete,
  )

  private def ofProject[A](key: SettingKey[A]): Setting[A] = key := (ThisProject / Zero / key).value

  private def asked: Setting[DownloadConfig] =
    schemaRegistryAsked := DownloadConfig(
      schemaRegistryUrls.value,
      schemaRegistrySubjects.value,
      schemaRegistryTargetFolder.value.toPath,
      schemaRegistryCleanup.value,
      schemaRegistryTimeout.value,
      schemaRegistryAuth.value,
      schemaRegistryProperties.value,
      schemaRegistryParallelism.value,
      schemaRegistryRetries.value,
    )

  private def download: Setting[Task[Unit]] =
    schemaRegistryDownload := Def.uncached {
      val _ = schemaRegistrySchemaFiles.value
    }

  private def published: Setting[PublishConfig] =
    schemaRegistryPublished := PublishConfig(
      schemaRegistryUrls.value,
      schemaRegistryRegistrations.value,
      schemaRegistryNormalize.value,
      schemaRegistryTimeout.value,
      schemaRegistryAuth.value,
      schemaRegistryProperties.value,
      schemaRegistryRetries.value,
    )

  private def register: Setting[Task[Unit]] =
    schemaRegistryRegister := Def.uncached {
      val log = streams.value.log
      reported(Publish.register(schemaRegistryPublished.value), log)
    }

  private def testCompatibility: Setting[Task[Unit]] =
    schemaRegistryTestCompatibility := Def.uncached {
      val log = streams.value.log
      reported(Publish.check(schemaRegistryPublished.value), log)
    }

  private def validate: Setting[Task[Unit]] =
    schemaRegistryValidate := Def.uncached {
      val log = streams.value.log
      reported(Publish.validate(schemaRegistryPublished.value), log)
    }

  private def access: Def.Initialize[RegistryAccess] = Def.setting(
    RegistryAccess(
      schemaRegistryUrls.value,
      schemaRegistryTimeout.value,
      schemaRegistryAuth.value,
      schemaRegistryProperties.value,
      schemaRegistryRetries.value,
    ),
  )

  private def listSubjects: Setting[Task[Unit]] =
    schemaRegistryListSubjects := Def.uncached {
      val log = streams.value.log
      SubjectList.run(access.value, schemaRegistrySubjectFilter.value, schemaRegistryParallelism.value) match {
        case Left(message)  => failed(message)
        case Right(listing) =>
          listing.lines.foreach(line => log.info(line))
          listing.warnings.foreach(warning => log.warn(warning))
      }
    }

  private def setCompatibility: Setting[Task[Unit]] =
    schemaRegistrySetCompatibility := Def.uncached {
      val log = streams.value.log
      reported(Levels.run(access.value, schemaRegistryGlobalCompatibility.value, schemaRegistryCompatibility.value), log)
    }

  private def delete: Setting[InputTask[Unit]] =
    schemaRegistryDelete := {
      val arguments = Def.spaceDelimited("<subject> [<version>] [--permanent]").parsed
      val log       = streams.value.log
      reported(Deletion.run(access.value, arguments), log)
    }

  private def reported(outcome: Either[String, PublicationReport], log: Logger): Unit =
    outcome match {
      case Left(message) => failed(message)
      case Right(report) =>
        report.done.foreach(line => log.info(line))
        report.warnings.foreach(warning => log.warn(warning))
        report.causes.foreach(cause => log.trace(cause))
        if (report.problems.nonEmpty) failed(report.problems.mkString("\n"))
    }

  private def files(config: DownloadConfig, log: Logger): Seq[File] =
    Download.run(config) match {
      case Left(error)   => failed(error.message)
      case Right(report) =>
        report.warnings.foreach(warning => log.warn(warning))
        log.info(s"${report.files.size} schema files in ${config.targetFolder}")
        report.files.map(_.toFile)
    }

  private def failed(message: String): Nothing = throw new MessageOnlyException(message)
}
