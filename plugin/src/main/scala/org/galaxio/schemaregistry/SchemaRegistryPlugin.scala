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

    val schemaRegistryUrls: SettingKey[Seq[String]]                = settingKey("The addresses of the Schema Registry")
    val schemaRegistrySubjects: SettingKey[Seq[RegistrySubject]]   = settingKey("The schemas to download")
    val schemaRegistryTargetFolder: SettingKey[File]               = settingKey("The folder the schema files are written to")
    val schemaRegistryCleanup: SettingKey[Boolean]                 =
      settingKey("Removes the files the plugin wrote for schemas that are no longer needed")
    val schemaRegistryTimeout: SettingKey[FiniteDuration]          =
      settingKey("How long one request may take, with its retries")
    val schemaRegistryAuth: SettingKey[Option[SchemaRegistryAuth]] = settingKey("How to authenticate to the registry")
    val schemaRegistryProperties: SettingKey[Map[String, String]]  = settingKey("Settings of the Confluent client")
    val schemaRegistryParallelism: SettingKey[Int]                 = settingKey("How many schemas are read at once")
    val schemaRegistryRetries: SettingKey[Int]                     = settingKey("How often a passing failure is tried again")
    val schemaRegistryDownload: TaskKey[Unit]                      = taskKey("Downloads the schemas and their references")
    val schemaRegistrySchemaFiles: TaskKey[Seq[File]]              = taskKey("The schema files, downloading the missing ones")
  }

  import autoImport.*

  override lazy val projectSettings: Seq[Setting[?]] = Seq(
    schemaRegistryUrls         := Seq("http://localhost:8081"),
    schemaRegistrySubjects     := Seq.empty,
    schemaRegistryTargetFolder := target.value / "schemas",
    schemaRegistryCleanup      := false,
    schemaRegistryTimeout      := 60.seconds,
    schemaRegistryAuth         := None,
    schemaRegistryProperties   := Map.empty,
    schemaRegistryParallelism  := 4,
    schemaRegistryRetries      := 3,
    schemaRegistrySchemaFiles  := Def.uncached {
      val log    = streams.value.log
      val config = DownloadConfig(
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
      Download.run(config) match {
        case Left(error)   => throw new MessageOnlyException(error.message)
        case Right(report) =>
          report.warnings.foreach(warning => log.warn(warning))
          log.info(s"${report.files.size} schema files in ${config.targetFolder}")
          report.files.map(_.toFile)
      }
    },
    schemaRegistryDownload     := Def.uncached {
      val _ = schemaRegistrySchemaFiles.value
    },
  )
}
