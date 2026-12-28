import org.galaxio.avro.RegistrySubject

lazy val root = (project in file("."))
  .settings(
    scalaVersion             := "2.12.21",
    schemaRegistryUrl        := s"http://127.0.0.1:1,${RegistryFixture.url}",
    schemaRegistryProperties := Map("max.retries" -> "1"),
    schemaRegistrySubjects += RegistrySubject(RegistryFixture.subject, 1),
  )
