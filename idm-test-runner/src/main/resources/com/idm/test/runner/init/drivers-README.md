Put extra JDBC driver jars (MySQL, DB2, …) in this folder. PostgreSQL, Oracle and SQL Server are built in.
A jar here does not replace a built-in driver: for those databases the built-in one is used, and run.log says so.

Driver jars are per tester and not committed: the workspace's `.gitignore` lists `drivers/*.jar`. A
driver runs its code on every run, so a committed one would run on every tester's machine after a pull,
chosen by nobody there. A jar that Git tracks is therefore not loaded: the run warns and says how to fix
it (`git rm --cached drivers/<name>.jar`).
