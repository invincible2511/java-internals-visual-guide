---
title: "How Java records, sealed types and pattern switch work internally: ObjectMethods, PermittedSubclasses and typeSwitch"
description: "How Java 21 records, sealed interfaces and pattern-matching switch compile: the Record attribute, ObjectMethods bootstrap, PermittedSubclasses, SwitchBootstraps.typeSwitch and MatchException."
---

# How Java records, sealed types and pattern switch work internally: ObjectMethods, PermittedSubclasses and typeSwitch

> [!TIP]
> **In one minute**
>
> - A record is an ordinary final class. Its `equals`, `hashCode` and `toString` are each a single `invokedynamic` call that the JDK links at run time.
> - A sealed type lists its allowed subtypes in the class file, and the JVM refuses to load any other class that tries to extend it.
> - A pattern `switch` asks one JDK method for the index of the first matching case, then jumps straight to that case.
> - So leave out `default` when switching over a sealed type: the compiler then flags every new subtype you forgot to handle, instead of hiding it.

Records, sealed types and pattern-matching `switch` are three language features that were designed together, and in OpenJDK 21 each one compiles to something small and visible in the class file. A record is an ordinary final class with extra attributes and three methods that delegate to a bootstrap method. A sealed type is a class file attribute that the JVM checks when a subclass loads. A pattern `switch` is an `invokedynamic` that returns the index of the first matching case, followed by a plain `tableswitch`. This chapter reads each one with `javap` and runs two small programs that print the results. Method and bootstrap names come from OpenJDK 21 and are implementation details where the specifications do not name them.

## What a record compiles to

[`RecordInternals.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/12-records-sealed-switch) declares `record Point(int x, int y) {}`. Running it prints:

```text
isRecord:        true
superclass:      java.lang.Record
final class:     true
component:       int x accessor=x
component:       int y accessor=y
declared fields: [private final x, private final y]
a == b:          false
a.equals(b):     true
same hashCode:   true
toString:        Point[x=1, y=2]
```

`javac` writes a `final` class that extends `java.lang.Record`, one `private final` field per component, the canonical constructor, one accessor per component, and a `Record` class file attribute that lists the components (JVMS 4.7.30). That attribute is what `Class.getRecordComponents()` reads. Two different objects with the same components are `equals` and have the same `hashCode`, and `toString` prints the component names.

The three object methods are not expanded into bytecode. `javap -c -p` shows each reduced to one `invokedynamic`:

```text
public final java.lang.String toString();
   1: invokedynamic #16,  0   // InvokeDynamic #0:toString:(LRecordInternals$Point;)Ljava/lang/String;
public final int hashCode();
   1: invokedynamic #20,  0   // InvokeDynamic #0:hashCode:(LRecordInternals$Point;)I
public final boolean equals(java.lang.Object);
   2: invokedynamic #24,  0   // InvokeDynamic #0:equals:(LRecordInternals$Point;Ljava/lang/Object;)Z
```

All three share one bootstrap entry, shown by `javap -v`:

```text
BootstrapMethods:
  0: REF_invokeStatic java/lang/runtime/ObjectMethods.bootstrap:(...)Ljava/lang/Object;
    Method arguments:
      RecordInternals$Point
      x;y
      REF_getField RecordInternals$Point.x:I
      REF_getField RecordInternals$Point.y:I
```

`ObjectMethods.bootstrap` receives the record class, the component names, and a getter handle per field, and builds a method handle for whichever of `toString`, `hashCode` or `equals` is being linked. The class file stays the same size however many components there are, and the JDK can change how it combines the field hashes without recompiling anything. The exact `hashCode` combination is not specified, so do not rely on its value.

A compact constructor (`Range { if (lo > hi) throw ...; }`) is the canonical constructor with your statements placed first and the field assignments added at the end by `javac`. The example's `Range(5, 1)` fails with `lo > hi` before any field is set.

## Sealed types in the class file

A `sealed` class or interface compiles to a `PermittedSubclasses` attribute that lists the allowed direct subtypes (JVMS 4.7.31). `javap -v` on `Shape` prints:

```text
PermittedSubclasses:
  RecordInternals$Circle
  RecordInternals$Square
```

and the program prints `Shape sealed: true` and `permitted: [Circle, Square]` through `Class.isSealed()` and `getPermittedSubclasses()`. The check is made by the JVM, not only by `javac`: when a class is loaded, the JVM verifies that a sealed direct superclass or superinterface lists it as permitted, and throws `IncompatibleClassChangeError` otherwise (JVMS 5.3.5). A class file compiled by hand cannot bypass a sealed hierarchy.

```mermaid
flowchart TB
    S["sealed interface Shape<br/>PermittedSubclasses: Circle, Square, Rect"] --> C["record Circle (final)"]
    S --> Q["record Square (final)"]
    S --> R["record Rect (final)"]
    X["any other class that says<br/>implements Shape"] -. "load fails:<br/>IncompatibleClassChangeError" .-> S
```

Records are implicitly final, so they satisfy the rule that every permitted subclass must be `final`, `sealed` or `non-sealed` without saying so.

## What a pattern switch compiles to

[`PatternSwitch.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/12-records-sealed-switch) switches over a sealed `Shape` with a guard, a type pattern and a record pattern, and over an `Object` with `case null`:

```text
dot
circle r=2.0
square 3.0
rect 2.0x5.0
null, big int, int, string of 3, other
```

The bytecode of `describe` is not a chain of `instanceof` tests. It is:

```text
11: invokedynamic #13,  0   // InvokeDynamic #0:typeSwitch:(Ljava/lang/Object;I)I
16: tableswitch   { // 0 to 3
    ...
48: new   java/lang/MatchException
```

with this bootstrap entry:

```text
0: REF_invokeStatic java/lang/runtime/SwitchBootstraps.typeSwitch:(...)Ljava/lang/invoke/CallSite;
  Method arguments:
    PatternSwitch$Circle
    PatternSwitch$Circle
    ...
```

The static arguments are the case labels in order, one per case. At run time `typeSwitch(selector, restart)` returns the index of the first label at or after `restart` that matches the selector, `-1` for `null`, and the label count when nothing matches. `javac` then emits an ordinary `tableswitch` on that index. A guard is compiled as code after the jump: when `case Circle c when c.r() == 0` matches the type but the guard is false, `javac` calls `typeSwitch` again with `restart` set to the next index, which keeps "first match wins" without evaluating earlier labels twice. A record pattern such as `Rect(double w, double h)` calls the accessors after the type test matches.

```mermaid
flowchart TB
    A["selector, restart = 0"] --> B["invokedynamic typeSwitch"]
    B --> C["tableswitch on returned index"]
    C --> D["case body"]
    C --> E["guard false:<br/>restart = index + 1"]
    E --> B
    C --> F["no label matched<br/>(sealed, exhaustive)"] --> G["throw MatchException"]
```

### Exhaustiveness and MatchException

A `switch` over a sealed type with no `default` is checked for exhaustiveness by `javac` (JLS 14.11.1.1). The `new MatchException` in the bytecode is the branch that should be unreachable. It is reachable only if the hierarchy changed after compilation, for example a new permitted record was added to `Shape` and `PatternSwitch` was not recompiled. Then the old switch throws `MatchException` instead of silently skipping a case. This is why a sealed `switch` without `default` is safer than one with a `default` that hides new subtypes. `MatchException` is also what an exception thrown inside a record pattern's accessor is wrapped in (JLS 14.30.2).

## Common misconceptions

- **"A record is a normal class with Lombok-style generated methods."** The accessors and constructor are real methods, but `toString`, `hashCode` and `equals` are `invokedynamic` calls to `ObjectMethods.bootstrap`, so no field-by-field bytecode is generated.
- **"Records are immutable all the way down."** The fields are `final`, so the references never change. A record holding a `List` or an array still holds a mutable object, and `equals` compares it with its own `equals`, which for arrays is identity.
- **"Sealed is only a compile-time rule."** It is a `PermittedSubclasses` attribute that the JVM enforces at class load time and that reflection exposes.
- **"A pattern switch is a series of `instanceof` checks."** It is one `invokedynamic` that returns an index, then a `tableswitch`, with a restart for guards.
- **"If the switch is exhaustive, nothing can reach the end."** `javac` adds a `MatchException` branch because the sealed hierarchy can change between compilation and run time.
- **"`default` is harmless on a sealed switch."** It makes the compiler stop checking exhaustiveness, so a new permitted subtype falls into `default` without any error.

## Check yourself

**1. What does `javap -c` show for a record's `equals`, and why is it that short?**

<details markdown="1">
<summary>Answer</summary>

One `invokedynamic` whose bootstrap method is `ObjectMethods.bootstrap`, with the component names and field getter handles as static arguments. The JDK builds the comparison when the call site is first linked, so the class file does not grow with the number of components.

</details>

**2. Where does the JVM store the list of permitted subclasses, and who checks it?**

<details markdown="1">
<summary>Answer</summary>

In the `PermittedSubclasses` class file attribute of the sealed class or interface. `javac` checks it at compile time and the JVM checks it again when a subclass is loaded, throwing `IncompatibleClassChangeError` if the subclass is not listed.

</details>

**3. In `case Circle c when c.r() == 0 -> ...` followed by `case Circle c -> ...`, how does the second case run when the guard is false?**

<details markdown="1">
<summary>Answer</summary>

The compiled code calls `typeSwitch` again with `restart` set to the index after the first case. It returns the index of the next label that matches, which is the second `Circle` case.

</details>

**4. You add `record Triangle` to `Shape` and recompile only `Shape`. What happens to an old `describe` with no `default`?**

<details markdown="1">
<summary>Answer</summary>

For a `Triangle`, `typeSwitch` finds no label and returns the label count, which falls to the generated branch that throws `MatchException`. Recompiling `describe` would instead fail at compile time because the switch does not cover all possible input values.

</details>

**5. Are two `Point(1, 2)` records the same object?**

<details markdown="1">
<summary>Answer</summary>

No. `a == b` is `false` and `a.equals(b)` is `true`. Records give value-based equality, not identity.

</details>

Next: [chapter 13](13-jit-inlining-and-escape-analysis.md) looks at what the JIT does with hot code: inlining, deoptimization and escape analysis.

## References

- [The Java Language Specification, Java SE 21, section 8.10: Record Classes](https://docs.oracle.com/javase/specs/jls/se21/html/jls-8.html#jls-8.10)
- [The Java Language Specification, Java SE 21, section 8.1.6: Permitted Direct Subclasses (sealed classes)](https://docs.oracle.com/javase/specs/jls/se21/html/jls-8.html#jls-8.1.6)
- [The Java Language Specification, Java SE 21, section 14.11: The switch Statement (exhaustiveness in 14.11.1.1)](https://docs.oracle.com/javase/specs/jls/se21/html/jls-14.html#jls-14.11)
- [The Java Language Specification, Java SE 21, section 14.30: Patterns](https://docs.oracle.com/javase/specs/jls/se21/html/jls-14.html#jls-14.30)
- [The Java Virtual Machine Specification, Java SE 21, section 4.7.30: The Record Attribute](https://docs.oracle.com/javase/specs/jvms/se21/html/jvms-4.html#jvms-4.7.30)
- [The Java Virtual Machine Specification, Java SE 21, section 4.7.31: The PermittedSubclasses Attribute](https://docs.oracle.com/javase/specs/jvms/se21/html/jvms-4.html#jvms-4.7.31)
- [The Java Virtual Machine Specification, Java SE 21, section 5.3.5: Deriving a Class from a class File Representation](https://docs.oracle.com/javase/specs/jvms/se21/html/jvms-5.html#jvms-5.3.5)
- [JEP 395: Records](https://openjdk.org/jeps/395)
- [JEP 409: Sealed Classes](https://openjdk.org/jeps/409)
- [JEP 440: Record Patterns](https://openjdk.org/jeps/440)
- [JEP 441: Pattern Matching for switch](https://openjdk.org/jeps/441)
- [`ObjectMethods.java` source, OpenJDK 21 (`toString`, `hashCode` and `equals` for records)](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/java.base/share/classes/java/lang/runtime/ObjectMethods.java)
- [`SwitchBootstraps.java` source, OpenJDK 21 (`typeSwitch`)](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/java.base/share/classes/java/lang/runtime/SwitchBootstraps.java)
- [`MatchException` API documentation, JDK 21](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/MatchException.html)
- [`Class.getPermittedSubclasses` API documentation, JDK 21](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Class.html#getPermittedSubclasses())
