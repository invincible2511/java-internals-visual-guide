---
title: "How Java strings work internally: compact strings, the string pool, deduplication and concatenation"
description: "How Java 21 stores strings: compact Latin-1 and UTF-16 encodings, the cached hash, interning and the string pool, GC deduplication and invokedynamic concatenation."
---

# How Java strings work internally: compact strings, the string pool, deduplication and concatenation

> [!TIP]
> **In one minute**
>
> - A string whose characters all fit in Latin-1 (English plus letters like é and ü) uses one byte per character; one € makes every character take two.
> - String literals come from a shared pool, which is why `==` sometimes seems to work. `==` compares objects, so compare text with `equals`.
> - With `-XX:+UseStringDeduplication`, the GC lets long-lived equal strings share one character array, which saves memory.
> - So use `StringBuilder` in loops: each `s += "x"` copies everything built so far, and the cost grows with the square of the length.

Strings are usually the most common objects on a Java heap, so the JDK and the JVM give them more special treatment than any other class: a storage format that adapts to the characters in each string, a pool of shared instances for literals, an optional GC feature that merges duplicate contents, and a concatenation operator whose implementation is chosen at run time. This chapter looks at each one in OpenJDK 21. The private field names it shows are implementation details, not part of the API contract.

## What a String object holds

In JDK 21 `java.lang.String` has four instance fields ([`String.java`](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/java.base/share/classes/java/lang/String.java)):

- `value`, a `byte[]` holding the characters;
- `coder`, which says how those bytes are encoded: `LATIN1` (0) or `UTF16` (1);
- `hash`, the cached hash code;
- `hashIsZero`, which records that the hash code was computed and really is 0.

```mermaid
flowchart LR
    subgraph obj["String object: 24 bytes"]
        direction TB
        f1["header: 12 B"]
        f2["value: reference, 4 B"]
        f3["hash: int, 4 B"]
        f4["coder: byte, hashIsZero: boolean,<br/>then 2 B of padding"]
    end
    f2 -->|"coder = LATIN1"| a1["byte[12] for 'hello, world'<br/>1 byte per char, 32 B with header"]
    f2 -.->|"coder = UTF16"| a2["byte[20] for 'price: 5 €'<br/>2 bytes per char, 40 B with header"]
```

### Compact strings

Before JDK 9, `value` was a `char[]`, so every character took two bytes. JEP 254 replaced it with a `byte[]` plus the `coder` flag. When a string is created, the JDK checks its characters: if every one is in ISO-8859-1 (Latin-1, code points U+0000 to U+00FF) the string is stored with one byte per character, otherwise the whole string is stored as UTF-16 with two bytes per character. The decision is per string. `StringBuilder` uses the same representation and switches its buffer to UTF-16 the first time a character outside Latin-1 is appended.

[`StringLayout.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/09-strings) reads the private fields (with `--add-opens java.base/java.lang=ALL-UNNAMED`, read-only) and measures each string's heap size the same way chapter 2 measures objects. It printed:

```text
1. Encoding chosen per string (CompactStrings=true)
   "hello, world"                 length()=12  coder=LATIN1  value=byte[12]  heap ~56 bytes
   "café"                    length()= 4  coder=LATIN1  value=byte[ 4]  heap ~48 bytes
   "price: 5 €"              length()=10  coder=UTF16   value=byte[20]  heap ~64 bytes
   same, .substring(0, 5)         length()= 5  coder=LATIN1  value=byte[ 5]  heap ~48 bytes
   "😀" (one emoji)     length()= 2  coder=UTF16   value=byte[ 4]  heap ~48 bytes
   "" (empty)                     length()= 0  coder=LATIN1  value=byte[ 0]  heap ~40 bytes
```

Reading it:

- `é` (U+00E9) is in Latin-1, so `café` still takes one byte per character. The euro sign (U+20AC) is not, and one euro sign makes all ten characters of its string take two bytes each.
- `substring(0, 5)` of the UTF-16 string is `price`, which fits in Latin-1, so the new string is compact again. Every string gets its own encoding when it is created.
- `length()` counts UTF-16 code units, not characters as a reader sees them. The emoji U+1F600 lies outside the 16-bit range, is stored as a surrogate pair, and has a length of 2 (`codePointCount` returns 1).
- The `String` object itself is 24 bytes: a 12-byte header, 4 + 4 + 1 + 1 bytes of fields, padded to a multiple of 8. The rest is the array: a 16-byte header plus the characters, also rounded up to 8. With the default compressed references, a short string costs about 40 bytes plus its characters.

Running the same program with `-XX:-CompactStrings` turns the feature off, and every string is stored as UTF-16:

```text
1. Encoding chosen per string (CompactStrings=false)
   "hello, world"                 length()=12  coder=UTF16   value=byte[24]  heap ~64 bytes
   "café"                    length()= 4  coder=UTF16   value=byte[ 8]  heap ~48 bytes
   same, .substring(0, 5)         length()= 5  coder=UTF16   value=byte[10]  heap ~56 bytes
```

### The cached hash code

`String.hashCode()` is defined by the API as `s[0]*31^(n-1) + s[1]*31^(n-2) + ... + s[n-1]` in `int` arithmetic, so it costs one pass over the string. The result is stored in the `hash` field the first time it is computed. A hash code that is genuinely 0 cannot be told apart from "not computed yet" by `hash` alone, which is what `hashIsZero` is for:

```text
2. The hash code is computed on first use and cached in the object
   before hashCode(): hash=0 hashIsZero=false
   after  hashCode(): hash=99162322 hashIsZero=false (returned 99162322)
   "f5a5a608".hashCode()=0: hash=0 hashIsZero=true
```

The fields are written without synchronisation. A comment in `hashCode()` explains why that is safe: the computation is idempotent and derived from immutable state, and only one of the two fields is ever written, so a thread that reads a stale 0 just computes the same value again. This caching is part of why strings make good `HashMap` keys (chapter 8): the hash of a key that is looked up repeatedly is computed once.

## The string pool and `intern()`

The language guarantees that a string literal always refers to the same `String` instance, and so does any string-valued constant expression such as `"hel" + "lo"` (JLS 3.10.5, 15.29). These strings are "interned", as if by `String.intern()`, whose contract is: if the pool already holds an equal string, return that one; otherwise add this string to the pool and return it.

At the bytecode level a literal is an `ldc` instruction that refers to a `CONSTANT_String` entry in the class's constant pool. The first time that entry is resolved, the JVM looks for an equal interned string and, if there is none, creates one and interns it (JVMS 5.1). The resolved reference is then kept, so later executions of the same instruction do not search again (JVMS 5.4.3).

```mermaid
flowchart TD
    ldc(["ldc 'hello', first execution"]) --> look{"StringTable has an<br/>equal string?"}
    intern(["s.intern()"]) --> look
    look -->|yes| found["return the string<br/>already in the table"]
    look -->|"no, from ldc"| create["create a new String,<br/>add it, return it"]
    look -->|"no, from intern()"| add["add s itself,<br/>return s"]
```

[`StringPool.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/09-strings) compares several strings equal to `"hello"` with `==`, which tests whether they are the same object:

```text
1. Identity (==) of strings equal to "hello"
   "hello" == "hello"                           true
   "hello" == Other.greeting() (another class)  true
   "hello" == "hel" + "lo"                      true
   "hello" == helConst + "lo"                   true
   "hello" == hel + "lo"                        false
   "hello" == (hel + "lo").intern()             true
   "hello" == new String("hello")               false
   "hello".equals(new String("hello"))          true
```

- A literal in another class resolves to the same pooled instance, because both classes ask the same table.
- `"hel" + "lo"` and `helConst + "lo"` are constant expressions (`helConst` is a `final` local initialised with a constant, which makes it a constant variable, JLS 4.12.4). `javac` folds them to the literal `"hello"`; `javap` shows a plain `ldc`.
- `hel` is not `final`, so `hel + "lo"` is computed at run time and produces a new object (JLS 15.18.1). Interning it returns the pooled instance.
- `new String("hello")` always creates a new object. It shares the literal's `byte[]`, but it is a different `String`.

### StringTable in HotSpot

In HotSpot the pool is the **StringTable** ([`stringTable.cpp`](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/hotspot/share/classfile/stringTable.cpp)):

- The table is a concurrent hash table in native memory. Its entries are weak references to ordinary `String` objects in the heap (chapter 2), so an interned string that nothing else references can be garbage collected, and its entry is removed later.
- It starts with `-XX:StringTableSize` buckets, 65,536 by default on 64-bit JVMs ([`globals.hpp`](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/hotspot/share/runtime/globals.hpp)), and grows when the average number of entries per bucket goes above 2.
- `-XX:+PrintStringTableStatistics` prints its statistics when the JVM exits, and `jcmd <pid> VM.stringtable` prints them for a running JVM. For the `StringPool` example, which interns almost nothing itself, the table already held a few thousand strings from the JDK:

```text
StringTable statistics:
Number of buckets       :     65536 =    524288 bytes, each 8
Number of entries       :      4310 =     68960 bytes, each 16
Number of literals      :      4310 =    295960 bytes, avg  68.000
```

Calling `intern()` yourself is rarely necessary. It costs a hash-table lookup on every call, and the saving only appears when many equal strings would otherwise stay alive. When that is the problem, deduplication (next section) or a `HashMap` that maps each value to one canonical instance is usually easier to control.

## String deduplication in the GC

Applications often hold many equal strings that were created separately: values parsed from JSON, rows read from a database, the same status code in a million records. **String deduplication** lets the garbage collector find such strings and make them share one `byte[]`. It is off by default and enabled with `-XX:+UseStringDeduplication`. It was introduced for G1 in JEP 192; in JDK 21 Shenandoah also supports it, and Serial, Parallel and ZGC gained support in JDK 18.

```mermaid
flowchart LR
    subgraph before["Before"]
        direction TB
        a1["String A"] --> b1["byte[] customer-status-0"]
        a2["String B"] --> b2["byte[] customer-status-0"]
    end
    subgraph after["After deduplication"]
        direction TB
        a3["String A"] --> b3["byte[] customer-status-0"]
        a4["String B"] --> b3
        b4["second byte[]<br/>(now garbage)"]
    end
    before --> after
```

How it works, from the design notes in [`stringDedup.hpp`](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/hotspot/share/gc/shared/stringdedup/stringDedup.hpp):

1. While a GC marks or moves objects, it picks out `String` objects that are candidates: those that have survived `-XX:StringDeduplicationAgeThreshold` collections (3 by default) or have been promoted to the old generation. Short-lived strings are never touched.
2. A background deduplication thread processes the candidates concurrently with the application. It looks up each string's contents in a table of known arrays. If an equal array is already there, the string's `value` is switched to point at it; if not, the array is added to the table.
3. The `String` objects stay separate. Only the backing arrays are shared, which is safe because no code ever writes to a string's array.

[`Deduplication.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/09-strings) creates 10,000 strings with only 10 distinct values, each with its own array, then runs `System.gc()` and counts the distinct arrays. Without and with the flag:

```text
UseStringDeduplication=false
10,000 strings, 10 distinct values, 10,000 distinct String objects
  before any GC:  10,000 distinct byte[] arrays
  after 40 GC(s): 10,000 distinct byte[] arrays
  strings[0] == strings[10]: false, equals: true

UseStringDeduplication=true
10,000 strings, 10 distinct values, 10,000 distinct String objects
  before any GC:  10,000 distinct byte[] arrays
  after  1 GC(s):     10 distinct byte[] arrays
  strings[0] == strings[10]: false, equals: true
```

The full GC moved the young strings to the old generation, and strings promoted before reaching the age threshold are always candidates, so one GC was enough. In an application the same thing happens gradually as strings survive young collections. Adding `-Xlog:stringdedup` shows what the deduplication thread did; one run logged `10291/399.1K (deduped)`, about 300 more than the program's own 9,990 duplicates, from strings the JDK created.

Deduplication saves only the arrays: each duplicate still costs its 24-byte `String` object. It also costs GC and background CPU time, and it does nothing for strings that die young. Interned strings take part only on their own terms: their arrays can be shared with other strings, but are never replaced.

## Concatenation with `+`

Since JDK 9 (JEP 280), `javac` compiles a string concatenation that is not a constant expression to an `invokedynamic` instruction. The first time it runs, the bootstrap method `StringConcatFactory.makeConcatWithConstants` links an implementation for that call site; after that the call goes straight to the linked code. Chapter 1 shows the instruction in context. `javap -c -v` on `StringPool` shows the recipe the bootstrap method receives for `hel + "lo"`:

```text
82: invokedynamic #43,  0   // InvokeDynamic #0:makeConcatWithConstants:(Ljava/lang/String;)Ljava/lang/String;

BootstrapMethods:
  0: #142 REF_invokeStatic java/lang/invoke/StringConcatFactory.makeConcatWithConstants:(...)
    Method arguments:
      #138 \u0001lo
```

In the recipe, `\u0001` marks a run-time argument and the other characters are constants, so `\u0001lo` means "the first argument, then `lo`". Because the strategy is chosen when the call site is linked, a newer JDK can concatenate faster without the class being recompiled.

What `invokedynamic` does not change is that each concatenation produces a new `String` (JLS 15.18.1). In a loop, `s += "x"` copies everything built so far on every iteration. The second part of `StringPool` builds a 20,000-character string both ways and counts the bytes the thread allocated:

```text
2. Building a 20,000-character string one character at a time
   s += "x"        allocated   200,880,768 bytes (result length 20,000)
   StringBuilder   allocated        94,760 bytes (result length 20,000)
```

The `+=` loop allocates arrays of length 1, 2, 3, ... 20,000, which add up to about 200 million bytes: the cost grows with the square of the length. The builder grows one buffer by doubling it and copies the result once in `toString()`. The JLS lets a compiler avoid intermediate strings within one expression, but not across loop iterations. Use `StringBuilder`, `String.join` or a `StringJoiner` when building a string in a loop; a single `a + b + c` expression is fine as it is.

## Common misconceptions

- **"Java strings use two bytes per character."** Since JDK 9 a string whose characters are all in Latin-1 uses one byte per character. One character outside Latin-1 makes the whole string UTF-16.
- **"`length()` is the number of characters."** It is the number of UTF-16 code units. Characters outside the Basic Multilingual Plane, such as most emoji, count as two. Use `codePointCount` to count code points.
- **"Interned strings live in PermGen and are never collected."** The pool has been in the heap since JDK 7, PermGen is gone, and HotSpot's StringTable holds its strings weakly.
- **"String deduplication makes equal strings `==`."** It shares the backing arrays. The `String` objects stay distinct, and `==` still compares objects.
- **"`javac` turns `+` into `StringBuilder`."** It did before JDK 9. Now it emits `invokedynamic`, and the JDK decides how to concatenate at run time. Either way, `+=` in a loop creates a new string on every iteration.
- **"`new String("...")` is needed to get a copy."** Strings are immutable, so a copy is almost never needed, and `new String(String)` shares the original's array anyway.

## Check yourself

**1. How many bytes does the character data of `"Zürich"` take, and of `"Zürich €"`?**

<details markdown="1">
<summary>Answer</summary>

`ü` (U+00FC) is in Latin-1, so `"Zürich"` is stored as 6 bytes. The euro sign is not, so `"Zürich €"` is stored as UTF-16: 8 characters, 16 bytes. Each array also has a 16-byte header, and the `String` object is another 24 bytes.

</details>

**2. `String a = "id-" + 42;` and `String b = "id-42";`. Is `a == b` true?**

<details markdown="1">
<summary>Answer</summary>

Yes. `"id-" + 42` is a constant expression (a string literal plus an `int` literal), so `javac` folds it to `"id-42"` and both refer to the pooled instance. If `42` came from a non-`final` variable, `a` would be a new object and `a == b` would be false.

</details>

**3. Can an interned string be garbage collected?**

<details markdown="1">
<summary>Answer</summary>

Yes, in HotSpot. The StringTable holds weak references, so once no class constant pool or other live object refers to the string, the GC can reclaim it and its table entry is cleaned up.

</details>

**4. With `-XX:+UseStringDeduplication`, why might a service that parses many short-lived JSON payloads see no benefit?**

<details markdown="1">
<summary>Answer</summary>

Only strings that survive several collections, or are promoted to the old generation, become candidates. Strings that die young are never deduplicated; they are simply collected. Deduplication helps when many equal strings stay alive for a long time.

</details>

**5. Why does `s += x` in a loop allocate so much more than `StringBuilder`, even though `+` compiles to `invokedynamic`?**

<details markdown="1">
<summary>Answer</summary>

Each `+=` is a separate concatenation that must produce a new `String` containing everything built so far, so the total copied grows with the square of the final length. `invokedynamic` chooses how one concatenation is done; it cannot merge concatenations across loop iterations.

</details>

## References

- [JEP 254: Compact Strings](https://openjdk.org/jeps/254)
- [JEP 192: String Deduplication in G1](https://openjdk.org/jeps/192)
- [JEP 280: Indify String Concatenation](https://openjdk.org/jeps/280)
- [JDK 18 release notes (string deduplication for Serial, Parallel and ZGC)](https://www.oracle.com/java/technologies/javase/18-relnote-issues.html)
- [The Java Language Specification, Java SE 21, section 3.10.5: String Literals](https://docs.oracle.com/javase/specs/jls/se21/html/jls-3.html#jls-3.10.5)
- [The Java Language Specification, Java SE 21, section 4.12.4: final Variables (constant variables)](https://docs.oracle.com/javase/specs/jls/se21/html/jls-4.html#jls-4.12.4)
- [The Java Language Specification, Java SE 21, section 15.18.1: String Concatenation Operator +](https://docs.oracle.com/javase/specs/jls/se21/html/jls-15.html#jls-15.18.1) and [15.29: Constant Expressions](https://docs.oracle.com/javase/specs/jls/se21/html/jls-15.html#jls-15.29)
- [The Java Virtual Machine Specification, Java SE 21, section 5.1: The Run-Time Constant Pool](https://docs.oracle.com/javase/specs/jvms/se21/html/jvms-5.html#jvms-5.1) and [5.4.3: Resolution](https://docs.oracle.com/javase/specs/jvms/se21/html/jvms-5.html#jvms-5.4.3)
- [`String` API documentation, JDK 21 (`intern`, `hashCode`, `length`)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/String.html)
- [`StringConcatFactory` API documentation, JDK 21 (recipe format)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/invoke/StringConcatFactory.html)
- [The `java` command, JDK 21 (`-XX:-CompactStrings`, `-XX:+UseStringDeduplication`, `-XX:StringDeduplicationAgeThreshold`)](https://docs.oracle.com/en/java/javase/21/docs/specs/man/java.html)
- [`String.java` source, OpenJDK 21 (fields, `hashCode`)](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/java.base/share/classes/java/lang/String.java)
- [`AbstractStringBuilder.java` source, OpenJDK 21 (Latin-1 buffer and inflation)](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/java.base/share/classes/java/lang/AbstractStringBuilder.java)
- [`stringTable.cpp` source, OpenJDK 21 (StringTable)](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/hotspot/share/classfile/stringTable.cpp)
- [`stringDedup.hpp` source, OpenJDK 21 (deduplication design notes)](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/hotspot/share/gc/shared/stringdedup/stringDedup.hpp)
- [`globals.hpp` source, OpenJDK 21 (`StringTableSize` default)](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/hotspot/share/runtime/globals.hpp)

Next: [How Java exceptions work internally](10-exceptions-and-stack-traces.md) follows an exception from the exception table `javac` writes to the stack trace in a log, and shows what each step costs.
