---
title: "Class Data Sharing and JVM startup: the default CDS archive, AppCDS, what is archived and a pointer to Project Leyden"
description: "How HotSpot class data sharing speeds up startup, what the default JDK archive contains, how to make an application archive with -XX:ArchiveClassesAtExit and -XX:SharedArchiveFile, and how -Xlog:class+load shows which classes came from the shared objects file."
---

# Class Data Sharing and JVM startup: the default CDS archive, AppCDS, what is archived and a pointer to Project Leyden

> [!TIP]
> **In one minute**
>
> - Every JVM start parses and checks hundreds of classes. Class Data Sharing (CDS) saves that finished work in a file and maps it into memory next time.
> - The JDK ships a default archive of its own classes and uses it automatically, so you already get part of the benefit.
> - You can archive your own classes too: run once with `-XX:ArchiveClassesAtExit=app.jsa`, then start with `-XX:SharedArchiveFile=app.jsa`.
> - So if startup time matters, try an application archive, and rebuild it when the JDK or class path changes. It does not speed up warmed-up code.

Chapter 1 showed that a class goes through loading, linking and initialization before it can run, and chapter 13 showed that code starts out interpreted. A short-lived program or a freshly started service spends much of its first second on exactly this work, repeated for hundreds of classes that every Java program shares. Class Data Sharing (CDS) stores the result of that work in a file and maps the file into memory on the next start. This chapter explains what is in the file, how to make one for your own application, and how to see the effect in the class loading log. The program prints the output shown, and timings are labelled as machine dependent.

## The cost being avoided

Loading a class from a `.class` file or a JAR means finding and reading the bytes, parsing them, checking the format, building the VM's internal metadata (class, method and constant pool structures), verifying the bytecode and linking. A small hello world on JDK 21 loads several hundred classes before `main` runs, because the VM and the core library need them. Doing all of that on every start is wasted work, since the result is the same each time.

With CDS, the JVM does it once, at dump time, and writes the parsed and verified metadata into an archive. At startup it maps the archive into the address space with `mmap`. Mapped pages are read lazily by the operating system, and several JVMs on one machine can share the same physical pages, which is where the name comes from.

```mermaid
flowchart TB
    A["Class file or JAR"] --> B["Parse, verify, link<br/>(slow, every start)"]
    B --> C["In-memory class metadata"]
    A --> D["Dump time: do the work once<br/>write archive file"]
    D --> E["Archive file (.jsa)"]
    E --> F["Run time: map the file<br/>(fast)"]
    F --> C
```

## The default archive

Since JDK 12 ([JEP 341](https://openjdk.org/jeps/341)) the JDK ships with a default CDS archive of classes the JDK itself uses at startup, and the JVM uses it automatically. It is generated when the JDK is built and lives in the JDK's `lib/server` directory as `classes.jsa`. You do not pass any flag to use it: `-Xshare:auto` is the default, which means "use the archive if it can be mapped, and carry on without it if it cannot". `-Xshare:off` turns it off, and `-Xshare:on` fails the start if it cannot be used, which is useful in tests to catch a silently missing archive.

The archive covers classes of the boot, platform and application loaders that come from the JDK, chosen by running a list of typical programs when the JDK is built. It also holds a few pre-built heap objects, such as interned strings and class mirrors, that the VM would otherwise allocate at startup, when the collector in use can map them.

## Seeing it: -Xlog:class+load

Each class load log line ends with where the class came from. Timestamps and paths below are machine dependent:

```text
[0.014s][info][class,load] java.lang.Object source: shared objects file
[0.052s][info][class,load] AppCds$Greeter source: file:/.../target/examples/16-class-data-sharing/
```

`source: shared objects file` means the class came from a CDS archive. `source: jrt:/java.base` means it was loaded from the JDK's runtime image, and `source: file:` or `jar:` means it came from your class path. Counting these lines is a direct measure of how much of your startup is covered by an archive. Lambda forms and other classes generated at run time show a source such as `__JVM_LookupDefineClass__`.

## AppCDS: archiving your application classes

The default archive cannot contain your classes, since the JDK build knows nothing about them. Application Class-Data Sharing ([JEP 310](https://openjdk.org/jeps/310)) lets you archive application classes too, and [JEP 350](https://openjdk.org/jeps/350) made it a simple two-step process by adding a dynamic archive written when the JVM exits. The two flags are:

- `-XX:ArchiveClassesAtExit=app.jsa` runs the program normally and, when it exits, writes every class it loaded that is not already in the base archive to `app.jsa`. The dynamic archive sits on top of the default one.
- `-XX:SharedArchiveFile=app.jsa` uses that archive on later runs. In newer JDKs, `-XX:+AutoCreateSharedArchive -XX:SharedArchiveFile=app.jsa` combines both: the JVM creates or refreshes the file itself when it is missing or stale.

The archive is only valid for the same JDK build and for a class path that is the same as at dump time, or a prefix of it. The JVM checks this at startup and, under `-Xshare:auto`, quietly ignores an archive that does not match. Only classes from JAR files can be archived: classes in a plain directory on the class path are not, which is why the example packs its classes into a JAR first. The dump run must also be representative: a class it never loaded is not in the archive and loads the normal way.

```mermaid
flowchart TB
    A["Run 1: -XX:ArchiveClassesAtExit=app.jsa<br/>normal run, archive written at exit"] --> B["app.jsa<br/>on top of the JDK base archive"]
    B --> C["Run 2 and later: -XX:SharedArchiveFile=app.jsa<br/>classes mapped, not parsed or verified"]
    D["JDK or class path changed"] --> E["Archive rejected under -Xshare:auto<br/>classes load the normal way"]
```

## The example

[`AppCds.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/16-class-data-sharing) starts child JVMs of itself with `-Xlog:class+load` and counts the log lines. It runs once with the default archive, once with `-XX:ArchiveClassesAtExit` to write `target/cds/app.jsa`, and once with `-XX:SharedArchiveFile`. The archive and the JAR go under `target/`, which git ignores, and the program deletes them at the end. The output is:

```text
1. default archive: most classes shared: true
   AppCds$Greeter shared: false, loaded from file: true
2. archive written: true
3. with AppCDS: AppCds$Greeter shared: true, loaded from file: false
MACHINE-DEPENDENT: child run, default 570 ms, AppCDS 415 ms; classes shared 761/790 and 705/722
```

The first run shows the default archive covering most loaded classes but not the application's own nested class. The third shows that class now coming from the shared objects file. The last line is only an order of magnitude: class counts depend on the JDK build, platform and collector, and the times include starting a JVM and the work of the program. For a program this small the saving is small, and an application with thousands of classes gains more. Measure yours.

## What is archived and what is not

- Archived: parsed and verified metadata for JDK classes (base archive) and for classes from JARs (dynamic archive), a limited form of lambda proxy classes, and some heap objects in the base archive.
- Not archived: classes from directories, classes generated at run time without a class file (the `LambdaForm` classes in the log), and anything the dump run never loaded.
- Not saved: JIT-compiled code and profiling data. CDS shortens class loading, but the program still starts in the interpreter and warms up as in chapter 13.

## What varies by machine

- Every timestamp, address and millisecond figure, and the number of classes loaded and shared, change between runs, JDK builds, operating systems and collectors.
- Whether the default archive exists depends on the JDK distribution: a custom or minimal build may not ship `classes.jsa`, and then `-Xshare:auto` simply loads everything from the runtime image.
- Archive files are specific to a JDK build and platform and cannot be moved between them.
- The benefit depends on how many classes the application loads and how much of startup is class loading rather than your own initialization.

## Project Leyden

CDS archives class metadata. [Project Leyden](https://openjdk.org/projects/leyden/) is the OpenJDK effort to go further, with the aim of improving startup time, time to peak performance and footprint by shifting work from run time to earlier phases, for example by also caching loaded and linked classes, profiles and compiled code. Those features arrived after JDK 21, so the examples here use CDS only. Check the project page for what your JDK includes.

## Common misconceptions

- **"CDS is something you enable."** The default archive is used automatically. You add flags only to build an application archive or to turn it off.
- **"CDS makes the program faster once it is running."** It reduces startup time and per-process memory. Steady-state speed comes from the JIT and is not affected.
- **"An archive from one build works on another."** It does not. A different JDK build or a changed class path makes the JVM ignore the archive, quietly under `-Xshare:auto`.
- **"Shared means shared between threads."** It means the mapped archive pages can be shared between JVM processes on one machine.
- **"Classes in a directory are archived too."** Only classes in JAR files are.

## Check yourself

**1. What does `source: shared objects file` mean in `-Xlog:class+load` output?**

<details markdown="1">
<summary>Answer</summary>

The class was taken from a CDS archive, so its metadata was mapped from the archive file instead of being parsed and verified from a class file.

</details>

**2. Why does the example pack its classes into a JAR?**

<details markdown="1">
<summary>Answer</summary>

CDS archives only classes loaded from JAR files. With a plain directory on the class path the dump does not archive them.

</details>

**3. How do you create and then use an application archive?**

<details markdown="1">
<summary>Answer</summary>

Run once with `-XX:ArchiveClassesAtExit=app.jsa`, then run with `-XX:SharedArchiveFile=app.jsa`. Newer JDKs also offer `-XX:+AutoCreateSharedArchive -XX:SharedArchiveFile=app.jsa`, which does both.

</details>

**4. What happens if the JDK or the class path changes after the archive was made?**

<details markdown="1">
<summary>Answer</summary>

The JVM detects the mismatch and, with the default `-Xshare:auto`, ignores the archive and loads classes the normal way. With `-Xshare:on` the start fails.

</details>

**5. Does CDS save JIT-compiled code?**

<details markdown="1">
<summary>Answer</summary>

No. It stores class metadata and some heap objects. The program still starts in the interpreter and compiles hot methods as it runs. Caching more than class data is the aim of Project Leyden.

</details>

## References

- [JEP 310: Application Class-Data Sharing](https://openjdk.org/jeps/310)
- [JEP 341: Default CDS Archives](https://openjdk.org/jeps/341)
- [JEP 350: Dynamic CDS Archives](https://openjdk.org/jeps/350)
- [`java` command reference, JDK 21 (`-Xshare`, `-XX:ArchiveClassesAtExit`, `-XX:SharedArchiveFile`)](https://docs.oracle.com/en/java/javase/21/docs/specs/man/java.html)
- [Class Data Sharing, JDK 21 Java Virtual Machine Guide](https://docs.oracle.com/en/java/javase/21/vm/class-data-sharing.html)
- [Project Leyden](https://openjdk.org/projects/leyden/)
- [`filemap.cpp` source, OpenJDK 21 (archive header and validation)](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/hotspot/share/cds/filemap.cpp)
- [`dynamicArchive.cpp` source, OpenJDK 21](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/hotspot/share/cds/dynamicArchive.cpp)

Next: [chapter 17](17-java-flight-recorder.md) covers how Java Flight Recorder records, stores and streams events with low overhead.
