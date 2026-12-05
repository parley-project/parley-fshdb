# Changelog

## 1.1.0 (unreleased)

### Changed (2026-12-05: one DAP implementation)

- `--attach` is a client of parley-fsh-dap (`AsyncDapClient` and its request, response and event classes) and no longer uses
  parley-dap's generated classes, so the protocol is in one place. fshdb's own DAP adapter (`FshdbAdapter`, `DapHost`) is
  removed: `--listen` and `--serve` have served parley-fsh-dap's adapter since 2026-12-04, and nothing used it. The pom no
  longer depends on parley-dap directly (parley-fsh-dap brings its JSON classes).

### Added (2026-12-05: run settings options)

- `--settings FILE` (a run settings file saved by Fsh Studio) and `--cwd DIR` (the folder the script starts in) for a script fshdb runs itself,
  interactive or `--listen`. The option wins over the file, and arguments after the script name win over the file's.
  Not accepted with `--serve` or `--attach`.

### Fixed (2026-12-04: Ctrl-C)

- Ctrl-C did nothing to `fshdb --listen --suspend` (waiting for a debugger), to a `--listen` whose script had ended, or to `--serve`:
  fsh takes Ctrl-C over when it makes a script's console and keeps it, to interrupt a running script. `CtrlC` puts fshdb's handler in front:
  a running script is given Ctrl-C as before, and otherwise fshdb ends (exit code 130; `--serve` also ends the scripts it launched).

### Changed (2026-12-04: restart)

- With `--listen`, a debugger's Restart runs the script again (the host makes it again on the same console, stopped before
  its first command, with the debugger's breakpoints); fshdb waits for the last script it ran and exits with its exit code.

### Added (2026-12-04: --serve)

- `fshdb --serve [HOST:]PORT` waits for debuggers that launch the scripts they ask for (parley-fsh-dap's
  `LaunchingServer`): what Fsh Studio's Debug Remote > "A script file on that machine" connects to. Any number of
  debuggers, each with its own script; no login or encryption (HOST defaults to 127.0.0.1).

### Changed (2026-12-01: inherits parley-parent)

- The pom inherits parley-parent (the groupId stays `us.bringardner`), so the license, developer, scm and the
  `snapshots` and `release` profiles come from the parent, and the jar records its commit, project version and build
  time in `META-INF/parley/build-info/parley-fshdb.properties`.
- The jar's `Automatic-Module-Name` is `us.bringardner.parley.fshdb` (it was `us.bringardner.fshdb`), the name the parent requires.

Built on fsh and parley-fsh-debug 1.1.0.

- Maven coordinates: `us.bringardner:fshdb` → `us.bringardner:parley-fshdb`, built on
  `us.bringardner:parley-fsh`. The all-in-one jar is `target/parley-fshdb-VERSION-all.jar`, and
  `bin/fshdb` looks for that name.
- Running and debugging come from parley-fsh-debug (`us.bringardner.fsh.debug`), a library shared
  with Fsh Studio, instead of Fsh Studio's jar, so fshdb no longer depends on the IDE (or has to
  leave out its user-interface libraries). Its all-in-one jar is about 2 MB smaller.
- The run settings are in `~/.fsh-studio/run-settings` (they were in `~/.fsh-ide`; they are not
  copied across).

- `break LINE hits N` stops on the Nth hit and every hit after it (it used to stop on the Nth
  only), the same as fsh-ide and the Loupe and Debug Adapter Protocol adapters.

## 1.0.0 (2026-10-21)

First version: a terminal debugger for shell scripts, built on fsh and fsh-ide's UI-free core.

- Breakpoints on file lines, with conditions (a command that must succeed) and hit counts;
  enable, disable, delete, clear.
- run, start (stop at the first statement), exec (no stopping), continue, step, next (over
  function calls), finish (out of the current function), kill.
- print, vars and set for the stopped script's variables (including `$1`, `$@`, `$#`, arrays);
  where for the running functions and sourced files; trace of each statement.
- list with breakpoint and current-line marks; edit with `$VISUAL`/`$EDITOR` (at the line),
  then reload; scripts on any parley-files file system (a remote script is edited as a local
  copy and written back).
- JLine 3 command line: history in ~/.fshdb_history, Tab completion, Ctrl-C pauses the script
  (twice stops it). -e and -x run commands first; commands can also come from standard input.
- The arguments and redirects fsh-ide keeps for a script (`~/.fsh-ide/run-settings`) are used,
  or the settings lines of a script saved by an earlier fsh-ide (#BjlIdeScriptArgs= ...), which
  run as blank lines. The script runs as it is in its file, so line numbers and `$LINENO` are
  the file's.
- One jar with everything (target/fshdb-<version>-all.jar) and a bin/fshdb launcher.
- `--listen [HOST:]PORT [--suspend]`: run the script in this console and let a debugger attach
  over the Debug Adapter Protocol (parley-dap): breakpoints with conditions and hit counts,
  stepping, pause, call stack, variables, set variable, evaluate (variables only), detach and
  re-attach.
- `--attach [HOST:]PORT`: the command-line debugger for a script started with `--listen`, in
  another console or on another machine, with the same commands. It starts a waiting script
  (run, or start to stop at its first statement) or attaches to a running one; stops and the
  script's end are shown above the prompt; quit leaves the script running, kill stops it.
- The DAP adapter lists its script (`loadedSources`) and honors `"stopOnEntry"` for a script
  waiting with `--suspend`.
- `DebugEngine`: the run, breakpoints and stopped state, shared by the command line and the
  DAP adapter. The command line works through `DebugTarget`, which `RemoteTarget` (the
  `--attach` DAP client) implements too.
- Variables include the running functions' `local` ones (needs fsh with the
  `ShellContext.getVariables()` locals fix).
