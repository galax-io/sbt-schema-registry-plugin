package org.galaxio.schemaregistry

/** How a new version of a subject must relate to the ones it holds; `written` is the name the registry gives it. */
enum CompatibilityLevel(val written: String) {
  case Backward           extends CompatibilityLevel("BACKWARD")
  case BackwardTransitive extends CompatibilityLevel("BACKWARD_TRANSITIVE")
  case Forward            extends CompatibilityLevel("FORWARD")
  case ForwardTransitive  extends CompatibilityLevel("FORWARD_TRANSITIVE")
  case Full               extends CompatibilityLevel("FULL")
  case FullTransitive     extends CompatibilityLevel("FULL_TRANSITIVE")
  case None               extends CompatibilityLevel("NONE")
}
