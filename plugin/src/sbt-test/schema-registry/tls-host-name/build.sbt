import org.galaxio.avro.{RegistryRegistration, RegistrySubject, SchemaRegistryAuth}

@transient lazy val verifyNothingSent =
  taskKey[Unit]("Fail if the registry behind the certificate for another host received a request")

lazy val root = (project in file("."))
  .settings(
    scalaVersion                := "2.12.21",
    schemaRegistryUrl           := TlsProxyFixture.foreignUrl,
    schemaRegistryProperties    := TlsProxyFixture.trust,
    schemaRegistryAuth          := Some(SchemaRegistryAuth.BasicAuth("sr-user", "sr-password")),
    schemaRegistryIncremental   := false,
    schemaRegistrySubjects += RegistrySubject(RegistryFixture.subject, 1),
    schemaRegistryRegistrations := Seq(
      RegistryRegistration(RegistryFixture.subject, baseDirectory.value / "src/main/avro/TlsOrder.avsc"),
    ),
    verifyNothingSent           := {
      val received = TlsProxyFixture.requestsToForeign
      if (received != 0) sys.error(s"The registry behind the certificate for another host received $received request(s)")
    },
  )
