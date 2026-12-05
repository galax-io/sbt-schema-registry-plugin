import com.fasterxml.jackson.databind.ObjectMapper
import org.galaxio.avro.RegistrySubject

import scala.jdk.CollectionConverters._

// Incremental download: second run should skip unchanged schemas.
lazy val root = (project in file("."))
  .settings(
    scalaVersion      := "2.12.21",
    schemaRegistryUrl := RegistryFixture.url,
    schemaRegistrySubjects += RegistrySubject(RegistryFixture.subject, 1),
    // The cache is keyed by the registry address the task was given: the manifest holds an entry of the subject's
    // version 1 for each of the two addresses used by `test`. `baseDirectory` is a second input: sbt 2 caches a task by
    // its inputs, and `streams` is not one of them.
    TaskKey[Unit]("checkCacheRegistries") := {
      val _        = baseDirectory.value
      // The download task's `streams` carry no configuration, whichever configuration the task is run in.
      val manifest = (schemaRegistryDownload / streams).value.cacheDirectory / ".schema-versions.json"
      val entries  = new ObjectMapper().readTree(manifest).get("schemaCache").get("entries").elements().asScala.toList
      val recorded = entries
        .filter(e => e.get("subject").asText == RegistryFixture.subject && e.get("version").asInt == 1)
        .map(_.get("registry").asText)
        .toSet
      List(RegistryFixture.url, RegistryFixture.url + "/").filterNot(recorded).foreach { registry =>
        sys.error(s"No cache entry of ${RegistryFixture.subject} v1 for registry $registry in $manifest")
      }
    },
  )
