package org.galaxio.schemaregistry

/** What a publication did: a line per schema done, the things worth a warning, and why the rest was not done. */
final case class PublicationReport(
    done: Seq[String],
    warnings: Seq[String],
    problems: Seq[String],
    causes: Seq[Throwable] = Seq.empty,
)

/** Publishes a plan to the registry. */
object Publication {

  private final case class Progress(versions: Map[String, Int], report: PublicationReport) {
    def done(line: String): Progress                                     = copy(report = report.copy(done = report.done :+ line))
    def warning(line: String): Progress                                  = copy(report = report.copy(warnings = report.warnings :+ line))
    def problem(line: String, cause: Option[Throwable] = None): Progress =
      copy(report = report.copy(problems = report.problems :+ line, causes = report.causes ++ cause))

    def failure(subject: String, error: RegistryError): Progress = problem(s"$subject: ${error.message}", error.cause)

    def at(subject: String, version: Int): Progress = copy(versions = versions.updated(subject, version))
  }

  private val Begun = Progress(Map.empty, PublicationReport(Seq.empty, Seq.empty, Seq.empty))

  /** Writes the plan in its order. What refers to a schema that was not written is left out, and the rest goes on. */
  def register(plan: Seq[Planned], registry: PublishingRegistry): PublicationReport = {
    val referred = plan.flatMap(_.siblings).toSet
    plan
      .foldLeft(Begun) { (progress, planned) =>
        draft(planned, progress.versions) match {
          case Left(missing) => progress.problem(s"${planned.subject} is not registered: it refers to $missing, which is not")
          case Right(draft)  => write(progress, planned.subject, draft, referred, registry)
        }
      }
      .report
  }

  /** Checks every schema of the plan against the versions its subject holds, and writes nothing. A sibling is taken in the
    * version the registry holds it in, or in its latest one when the registry holds it in another form or when the sibling
    * cannot be checked itself.
    */
  def check(plan: Seq[Planned], registry: PublishingRegistry): PublicationReport = {
    val referred    = plan.flatMap(_.siblings).toSet
    lazy val listed = registry.subjects()
    plan
      .foldLeft(Begun) { (progress, planned) =>
        draft(planned, progress.versions) match {
          case Left(missing) =>
            val skipped =
              s"${planned.subject} is not checked: the version of $missing, which it refers to, is not known to the registry"
            if (referred(planned.subject)) standing(progress, planned.subject, skipped, listed, registry)
            else progress.warning(skipped)
          case Right(draft)  =>
            val checked = verdict(progress, planned.subject, draft, registry)
            if (referred(planned.subject)) held(checked, planned.subject, draft, registry) else checked
        }
      }
      .report
  }

  private def verdict(progress: Progress, subject: String, draft: Draft, registry: PublishingRegistry): Progress =
    registry.check(subject, draft) match {
      case Right(Seq())   => progress.done(s"$subject: compatible")
      case Right(reasons) => progress.problem(s"$subject: incompatible: ${reasons.mkString("; ")}")
      case Left(error)    => progress.failure(subject, error)
    }

  /** The version of a sibling that what refers to it is checked against. */
  private def held(progress: Progress, subject: String, draft: Draft, registry: PublishingRegistry): Progress =
    registry.find(subject, draft) match {
      case Right(Found.Version(_, version)) => progress.at(subject, version)
      case Right(Found.NoSubject)           => progress
      case Left(error)                      => progress.failure(subject, error)
      case Right(Found.Unregistered)        =>
        registry.latest(subject) match {
          case Left(error)   => progress.failure(subject, error)
          case Right(latest) =>
            progress
              .at(subject, latest.version)
              .warning(
                s"$subject differs from its latest version ${latest.version}: " +
                  s"what refers to it is checked against version ${latest.version}",
              )
        }
    }

  /** What stands for a sibling that cannot be checked itself: the latest version the registry holds of it, if it holds one. */
  private def standing(
      progress: Progress,
      subject: String,
      skipped: String,
      listed: Either[RegistryError, Seq[String]],
      registry: PublishingRegistry,
  ): Progress =
    listed match {
      case Left(error)                                    => progress.warning(skipped).failure(subject, error)
      case Right(subjects) if !subjects.contains(subject) => progress.warning(skipped)
      case Right(_)                                       =>
        registry.latest(subject) match {
          case Left(error)   => progress.warning(skipped).failure(subject, error)
          case Right(latest) =>
            progress
              .at(subject, latest.version)
              .warning(s"$skipped; what refers to $subject is checked against its latest version ${latest.version}")
        }
    }

  /** The request for a schema, or the first sibling it refers to that has no version. */
  private def draft(planned: Planned, versions: Map[String, Int]): Either[String, Draft] = {
    val (missing, references) = planned.references.map {
      case PlannedReference.Versioned(name, subject, version) => Right(Reference(name, subject, version))
      case PlannedReference.Sibling(name, subject)            =>
        versions.get(subject).map(Reference(name, subject, _)).toRight(subject)
    }.partitionMap(identity)

    missing.headOption.toLeft(Draft(planned.kind, planned.body, references, planned.normalize))
  }

  private def write(
      progress: Progress,
      subject: String,
      draft: Draft,
      referred: Set[String],
      registry: PublishingRegistry,
  ): Progress = {
    def numbered(version: Int, id: Int) = progress.at(subject, version).done(s"$subject: version $version, id $id")

    registry.register(subject, draft) match {
      case Left(error)                                       => progress.failure(subject, error)
      case Right(Registered(id, Some(version)))              => numbered(version, id)
      case Right(Registered(id, None)) if !referred(subject) => progress.done(s"$subject: id $id")
      case Right(Registered(id, None))                       =>
        version(subject, draft, registry) match {
          case Right(version) => numbered(version, id)
          case Left(error)    =>
            progress.problem(s"$subject: it is written, but its version cannot be read: ${error.message}", error.cause)
        }
    }
  }

  private def version(subject: String, draft: Draft, registry: PublishingRegistry): Either[RegistryError, Int] =
    registry.find(subject, draft) match {
      case Right(Found.Version(_, version))            => Right(version)
      case Right(Found.Unregistered | Found.NoSubject) => Left(RegistryError.Permanent("the registry does not find it"))
      case Left(error)                                 => Left(error)
    }
}
