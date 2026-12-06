import org.galaxio.avro.SchemaRegistryAuth

val testUsername = "sr-user"
val testPassword = "s3cr3t p@ss"
val expectedShow = s"Some(BasicAuth($testUsername,***))"

def shellQuote(value: String): String =
  "'" + value.replace("'", "'\"'\"'") + "'"

@transient lazy val verifyDefaultAuth = taskKey[Unit]("Verify default schemaRegistryAuth is None")
@transient lazy val verifyMaskedValue = taskKey[Unit]("Verify schemaRegistryAuth masks password in toString")
@transient lazy val prepareShowCheck  = taskKey[Unit]("Generate isolated project for literal show check")
@transient lazy val verifyShowOutput  = taskKey[Unit]("Verify captured literal show output masks password")

lazy val defaultAuth = (project in file("default-auth"))
  .settings(
    scalaVersion      := "2.12.21",
    verifyDefaultAuth := {
      val current = schemaRegistryAuth.value
      if (current.nonEmpty || current.toString != "None")
        sys.error(s"Expected default schemaRegistryAuth to be None, got: $current")
    },
  )

lazy val root = (project in file("."))
  .settings(
    scalaVersion       := "2.12.21",
    schemaRegistryAuth := Some(SchemaRegistryAuth.BasicAuth(testUsername, testPassword)),
    verifyMaskedValue  := {
      val rendered = schemaRegistryAuth.value.toString
      if (rendered != expectedShow)
        sys.error(s"Expected schemaRegistryAuth.toString == '$expectedShow', got: '$rendered'")
      if (rendered.contains("s3cr3t") || rendered.contains(testPassword))
        sys.error(s"Password leaked in schemaRegistryAuth.toString: '$rendered'")
    },
    prepareShowCheck   := {
      val pluginVersion  = sys.props.getOrElse(
        "plugin.version",
        sys.error("plugin.version system property not set"),
      )
      val currentSbt     = sbtVersion.value
      val showDir        = baseDirectory.value / "target" / "show-check"
      IO.delete(showDir)
      IO.createDirectory(showDir / "project")
      IO.write(showDir / "project" / "build.properties", s"sbt.version=$currentSbt\n")
      IO.copyFile(baseDirectory.value / "project" / "plugins.sbt", showDir / "project" / "plugins.sbt")
      IO.write(showDir / ".sbtopts", "--server\n")
      IO.write(
        showDir / "build.sbt",
        s"""import org.galaxio.avro.SchemaRegistryAuth
           |
           |lazy val defaultAuth = (project in file("default-auth"))
           |  .settings(scalaVersion := "2.12.21")
           |
           |lazy val root = (project in file("."))
           |  .settings(
           |    scalaVersion       := "2.12.21",
           |    schemaRegistryAuth := Some(SchemaRegistryAuth.BasicAuth("$testUsername", "$testPassword")),
           |  )
           |""".stripMargin,
      )
      val ivyHome        = sys.props
        .get("sbt.ivy.home")
        .orElse(sys.props.get("ivy.home"))
        .getOrElse((file(sys.props("user.home")) / ".ivy2").getAbsolutePath)
      val forwardedProps = (Seq(
        "sbt.ivy.home" -> ivyHome,
        "ivy.home"     -> ivyHome,
      ) ++ Seq(
        "sbt.boot.directory",
        "sbt.global.base",
        "coursier.cache",
      ).flatMap(k => sys.props.get(k).map(k -> _)))
        .map { case (k, v) => shellQuote(s"-D$k=$v") }
        .mkString(" ")
      val pluginArg      = shellQuote(s"-Dplugin.version=$pluginVersion")
      val script         =
        s"""#!/usr/bin/env sh
           |set -eu
           |cd "$$(dirname "$$0")"
           |if ! env SBT_OPTS="-Dsbt.color=false -Dsbt.log.noformat=true -Dsbt.supershell=false" FORCE_COLOR=0 sbt -batch -no-colors $pluginArg $forwardedProps "show schemaRegistryAuth" > show-output.txt 2>&1; then
           |  cat show-output.txt >&2
           |  exit 1
           |fi
           |if ! env SBT_OPTS="-Dsbt.color=false -Dsbt.log.noformat=true -Dsbt.supershell=false" FORCE_COLOR=0 sbt -batch -no-colors $pluginArg $forwardedProps "show defaultAuth/schemaRegistryAuth" > show-default-output.txt 2>&1; then
           |  cat show-default-output.txt >&2
           |  exit 1
           |fi
           |""".stripMargin
      IO.write(showDir / "capture-show.sh", script)
    },
    verifyShowOutput   := {
      val showDir        = baseDirectory.value / "target" / "show-check"
      val showOut        = IO.read(showDir / "show-output.txt")
      val defaultOut     = IO.read(showDir / "show-default-output.txt")
      val expectedBanner = s"welcome to sbt ${sbtVersion.value}"
      if (!showOut.contains(expectedBanner))
        sys.error(s"Expected '$expectedBanner' in literal `show schemaRegistryAuth` output, got:\n$showOut")
      if (!showOut.linesIterator.exists(l => l.trim == s"[info] $expectedShow" || l.trim == expectedShow))
        sys.error(s"Expected '$expectedShow' line in literal `show schemaRegistryAuth` output, got:\n$showOut")
      if (showOut.contains("s3cr3t") || showOut.contains(testPassword))
        sys.error(s"Password leaked in literal `show schemaRegistryAuth` output:\n$showOut")
      if (!defaultOut.contains(expectedBanner))
        sys.error(s"Expected '$expectedBanner' in literal `show defaultAuth/schemaRegistryAuth` output, got:\n$defaultOut")
      if (!defaultOut.linesIterator.exists(l => l.trim == "[info] None" || l.trim == "None"))
        sys.error(s"Expected 'None' line in literal `show defaultAuth/schemaRegistryAuth` output, got:\n$defaultOut")
      if (defaultOut.contains("***") || defaultOut.contains("BasicAuth"))
        sys.error(s"Unexpected mask or BasicAuth in default `show defaultAuth/schemaRegistryAuth` output:\n$defaultOut")
    },
  )
