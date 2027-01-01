val seed           = taskKey[Unit]("registers a subject and makes the registry ask for the static token")
val askOAuthToken  = taskKey[Unit]("makes the registry ask for the token of the token server")
val bearerSent     = taskKey[Unit]("checks that every request carried the static token")
val oauthSent      = taskKey[Unit]("checks that the token was fetched and sent")
val optionalSent   = taskKey[Unit]("checks that the scope, the cluster and the pool were sent")
val refused        = taskKey[Unit]("checks that the download fails and that no message holds a secret")
val echoed             = taskKey[Unit]("checks that the token a registry repeats is starred")
val notAsked       = taskKey[Unit]("checks that the download fails and that nothing was asked")
val listedWithToken  = taskKey[Unit]("checks that the list was asked for with the token")
val repeatToken      = taskKey[Unit]("makes the registry refuse and repeat the token it was given")
val stopRepeating    = taskKey[Unit]("makes the registry answer again")
val listOthers     = taskKey[Unit]("puts another address on Kafka's list")
val listedOnce     = taskKey[Unit]("checks that the address was added once and the other one kept")

val staticToken = "static-token-value"
val allowed     = "org.apache.kafka.sasl.oauthbearer.allowed.urls"

def messages(outcome: Result[Unit]): String =
  outcome match {
    case Result.Inc(incomplete) =>
      Incomplete
        .allExceptions(incomplete)
        .flatMap(failure => Iterator.iterate(failure)(_.getCause).takeWhile(_ != null).take(16))
        .map(_.getMessage)
        .mkString("\n")
    case Result.Value(_)        => sys.error("the download succeeded")
  }

def secretFree(what: String, text: String): Unit =
  Seq(staticToken, "wrong-token", TokenServer.secret, "wrong-secret", TokenServer.token, "hunter2").foreach { secret =>
    Scenario.expect(s"a secret in $what: $text", text.contains(secret), false)
  }

schemaRegistryUrls     := Seq(Scenario.proxy.url)
schemaRegistrySubjects := Seq(RegistrySubject.latest(Scenario.subject("order")))
schemaRegistryRetries  := 0

seed := Def.uncached {
  Scenario.register(Scenario.subject("order"), "AVRO", Scenario.record("Order"))
  Scenario.proxy.requireAuthorization(s"Bearer $staticToken")
  Scenario.proxy.reset()
}

bearerSent := Def.uncached {
  val sent = Scenario.proxy.header("Authorization")
  Scenario.expect("requests", sent.nonEmpty, true)
  Scenario.expect("tokens", sent.distinct, Seq(s"Bearer $staticToken"))
  Scenario.proxy.reset()
}

askOAuthToken := Def.uncached {
  Scenario.proxy.requireAuthorization(s"Bearer ${TokenServer.token}")
  Scenario.proxy.reset()
  TokenServer.reset()
}

oauthSent := Def.uncached {
  Scenario.expect("token requests", TokenServer.requests.size, 1)
  Scenario.expect("grant", TokenServer.requests.exists(_.contains("grant_type=client_credentials")), true)
  Scenario.expect("tokens", Scenario.proxy.header("Authorization").distinct, Seq(s"Bearer ${TokenServer.token}"))
  Scenario.proxy.reset()
  TokenServer.reset()
}

optionalSent := Def.uncached {
  Scenario.expect("scope", TokenServer.requests.exists(_.contains("scope=schema-registry")), true)
  Scenario.expect("cluster", Scenario.proxy.header("target-sr-cluster").distinct, Seq("lsrc-1"))
  Scenario.expect("pool", Scenario.proxy.header("Confluent-Identity-Pool-Id").distinct, Seq("pool-1"))
  val manifests = Option(schemaRegistryTargetFolder.value.listFiles()).toSeq.flatten.filter(_.getName.startsWith("."))
  Scenario.expect("the cluster in the manifest", manifests.exists(file => IO.read(file).contains("lsrc-1")), true)
  Scenario.proxy.reset()
  TokenServer.reset()
}

refused := Def.uncached {
  secretFree("a message", messages(schemaRegistryDownload.result.value))
  secretFree("schemaRegistryAuth", schemaRegistryAuth.value.toString)
  Scenario.expect("a server was asked", Scenario.proxy.requests.nonEmpty || TokenServer.requests.nonEmpty, true)
  Scenario.proxy.reset()
  TokenServer.reset()
}

notAsked := Def.uncached {
  val reason = messages(schemaRegistryDownload.result.value)
  secretFree("a message", reason)
  Scenario.expect(
    s"the reason in $reason",
    reason.contains("schemaRegistryAuth") || reason.contains("has a login"),
    true,
  )
  Scenario.expect("requests to the registry", Scenario.proxy.requests, Seq.empty[String])
  Scenario.expect("requests for a token", TokenServer.requests, Seq.empty[String])
}

listedWithToken := Def.uncached {
  val sent = Scenario.proxy.header("Authorization")
  Scenario.expect("requests", sent.nonEmpty, true)
  Scenario.expect("tokens", sent.distinct, Seq(s"Bearer ${TokenServer.token}"))
  Scenario.proxy.reset()
}

repeatToken := Def.uncached {
  Scenario.proxy.repeatToken(true)
}

stopRepeating := Def.uncached {
  Scenario.proxy.repeatToken(false)
}

listOthers := Def.uncached {
  val _ = System.setProperty(allowed, "https://other.example/token")
}

listedOnce := Def.uncached {
  Scenario.expect("the list", System.getProperty(allowed), s"https://other.example/token,${TokenServer.url}")
}

echoed := Def.uncached {
  val reason = messages(schemaRegistryDownload.result.value)
  secretFree("a message", reason)
  Scenario.expect(s"the token starred in $reason", reason.contains("refused: ***"), true)
  Scenario.expect("the registry was asked", Scenario.proxy.requests.nonEmpty, true)
  Scenario.proxy.reset()
  TokenServer.reset()
}
