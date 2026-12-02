# Tracker definitions

The `.yml` files here are Cardigann tracker definitions copied unchanged from
[Jackett](https://github.com/Jackett/Jackett) (`src/Jackett.Common/Definitions`, commit
`8edfa0de3d05b4105790c61474572af41d7d8577`, 2026-12-02). They are Jackett's work, licensed under the
GNU General Public License version 2 (`LICENSE-GPL-2.0` here), and ship with the app as separate data files.
The app's own code, including the engine that reads them (`search/Cardigann*.kt`), is GPL-3.0.

Each file is one source of the release search. Only public definitions load: one with a login is refused.
To add a tracker, copy its definition here unchanged and check `SearchCoverageLiveTest` in CI.
To update one, copy the newer file from Jackett and update the commit above.
