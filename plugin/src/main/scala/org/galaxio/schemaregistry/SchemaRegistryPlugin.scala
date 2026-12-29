package org.galaxio.schemaregistry

import sbt.*
import sbt.Keys.*

/** The sbt keys of the plugin. */
object SchemaRegistryPlugin extends AutoPlugin {
  override def trigger: PluginTrigger = allRequirements

  object autoImport {
    type RegistrySubject = org.galaxio.schemaregistry.RegistrySubject
    val RegistrySubject: org.galaxio.schemaregistry.RegistrySubject.type = org.galaxio.schemaregistry.RegistrySubject

    val schemaRegistryUrls: SettingKey[Seq[String]]              = settingKey("The addresses of the Schema Registry")
    val schemaRegistrySubjects: SettingKey[Seq[RegistrySubject]] = settingKey("The schemas to download")
    val schemaRegistryTargetFolder: SettingKey[File]             = settingKey("The folder the schema files are written to")
    val schemaRegistryCleanup: SettingKey[Boolean]               =
      settingKey("Removes the files the plugin wrote for schemas that are no longer needed")
    val schemaRegistryDownload: TaskKey[Unit]                    = taskKey("Downloads the schemas and their references")
    val schemaRegistrySchemaFiles: TaskKey[Seq[File]]            = taskKey("The schema files, downloading the missing ones")
  }

  import autoImport.*

  override lazy val projectSettings: Seq[Setting[?]] = Seq(
    schemaRegistryUrls         := Seq("http://localhost:8081"),
    schemaRegistrySubjects     := Seq.empty,
    schemaRegistryTargetFolder := target.value / "schemas",
    schemaRegistryCleanup      := false,
    schemaRegistrySchemaFiles  := Def.uncached {
      val log    = streams.value.log
      val config = DownloadConfig(
        schemaRegistryUrls.value,
        schemaRegistrySubjects.value,
        schemaRegistryTargetFolder.value.toPath,
        schemaRegistryCleanup.value,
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
