package shoes.daemon.v1

/**
 * Restores the top-level message names the rest of this integration (and the
 * plan it was built from) codes against.
 *
 * The vendored `daemon.proto` sets no `option java_multiple_files`, so protoc
 * nests every message inside a single `DaemonOuterClass` wrapper -- the type
 * is really `shoes.daemon.v1.DaemonOuterClass.StartRequest`, not
 * `shoes.daemon.v1.StartRequest`. The proto is vendored byte-for-byte from
 * the shoes release and is never edited locally, so the fix lives here
 * instead. Nested enums (`Status.State`, `StopReply.Outcome`) resolve through
 * their message's alias already and are not aliased separately.
 *
 * Delete this file wholesale if a future shoes release adds
 * `option java_multiple_files = true;` -- a codegen-only option with no wire
 * effect (tonic, the daemon's own gRPC stack, ignores it), so picking it up
 * is a pure rename on this side.
 *
 * Nested enums are the one case that does NOT come along for free: Kotlin
 * does not resolve a nested classifier through a type-alias qualifier (a
 * long-standing compiler limitation, not an oversight here -- `Status.State`
 * fails to resolve even with `Status` aliased above), so `Status.State` and
 * `StopReply.Outcome` each need their own top-level alias too. Code that
 * wants the enum spells it `StatusState` / `StopReplyOutcome`, not the dotted
 * form.
 */
typealias HelloRequest = DaemonOuterClass.HelloRequest

typealias HelloReply = DaemonOuterClass.HelloReply

typealias StartRequest = DaemonOuterClass.StartRequest

typealias StartReply = DaemonOuterClass.StartReply

typealias StopRequest = DaemonOuterClass.StopRequest

typealias StopReply = DaemonOuterClass.StopReply

typealias StatusRequest = DaemonOuterClass.StatusRequest

typealias Status = DaemonOuterClass.Status

typealias StatsRequest = DaemonOuterClass.StatsRequest

typealias Stats = DaemonOuterClass.Stats

typealias LogsRequest = DaemonOuterClass.LogsRequest

typealias LogLine = DaemonOuterClass.LogLine

typealias StatusState = DaemonOuterClass.Status.State

typealias StopReplyOutcome = DaemonOuterClass.StopReply.Outcome
