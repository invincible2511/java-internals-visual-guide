---
title: "How Java lambdas work internally: invokedynamic, LambdaMetafactory and hidden classes"
description: "How Java 21 lambdas and method references work: the lambda$ methods javac writes, invokedynamic linkage through LambdaMetafactory, hidden classes, capture and its cost."
---

# How Java lambdas work internally: invokedynamic, LambdaMetafactory and hidden classes

> [!TIP]
> **In one minute**
>
> - `javac` moves a lambda's body into a private `lambda$` method and puts an `invokedynamic` instruction (a call linked at run time) where the lambda was.
> - The first time each lambda runs, the JDK generates a small hidden class for it, about a millisecond in the example; later runs take microseconds.
> - In OpenJDK 21, a lambda that captures nothing is one shared object. One that captures values creates a new object each time, holding copies of them.
> - One subtle difference: `obj::method` reads `obj` once, when the reference is made, but `() -> obj.method()` reads it on every call.

A lambda expression looks like a short anonymous class, but `javac` does not compile it into one. It moves the body into a private method of the enclosing class and leaves an `invokedynamic` instruction where the expression was. The first time that instruction runs, the JDK generates a small class that implements the functional interface, defines it as a hidden class, and from then on uses it to produce the function objects. This chapter follows a lambda and a method reference through each step in OpenJDK 21: what `javac` writes, how the call site is linked, what the generated class holds, when the same object is reused, and how a lambda shows up in a stack trace. The generated class names and field names it shows are implementation details, not part of any API contract.

## What javac writes

[`LambdaCapture.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/11-lambdas) has three small lambdas: one that uses only its parameter, one that uses a local variable, and one that uses an instance field.

```java
static IntUnaryOperator doubler() {
    return x -> x * 2;                  // captures nothing
}

static IntUnaryOperator adder(int n) {
    return x -> x + n;                  // captures the local variable n
}

IntUnaryOperator offset() {
    return x -> x + base;               // reads a field, so it captures this
}
```

`javac -d out LambdaCapture.java && javap -c -p out/LambdaCapture.class` shows each method reduced to one `invokedynamic` instruction, plus three methods that were not in the source:

```text
static java.util.function.IntUnaryOperator adder(int);
  Code:
     0: iload_0
     1: invokedynamic #17,  0   // InvokeDynamic #1:applyAsInt:(I)Ljava/util/function/IntUnaryOperator;
     6: areturn

java.util.function.IntUnaryOperator offset();
  Code:
     0: aload_0
     1: invokedynamic #20,  0   // InvokeDynamic #2:applyAsInt:(LLambdaCapture;)Ljava/util/function/IntUnaryOperator;
     6: areturn

private static int lambda$doubler$0(int);     // x * 2
private static int lambda$adder$1(int, int);  // x + n: the captured n comes first
private int lambda$offset$2(int);             // x + base: an instance method, because it uses this
```

Reading it:

- **The body becomes a method.** `javac` names it `lambda$` plus the enclosing method's name and a counter, and makes it `private` and `static`, unless the body uses `this` (explicitly or through an instance field or method), in which case it is a private instance method ([`LambdaToMethod.java`](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/jdk.compiler/share/classes/com/sun/tools/javac/comp/LambdaToMethod.java)). Captured values become extra leading parameters.
- **The expression becomes an `invokedynamic`.** Its descriptor reads like a factory method: the parameters are the values to capture (nothing, an `int`, or `this`), and the return type is the functional interface. The name, `applyAsInt`, is the interface method to implement.
- **No class is written for the lambda.** The only class file is `LambdaCapture.class`. The class that implements `IntUnaryOperator` does not exist until the program runs.

`javap -v` also prints the `BootstrapMethods` attribute (JVMS 4.7.23), which tells the JVM how to link each `invokedynamic`. The entry for `adder`:

```text
BootstrapMethods:
  1: #335 REF_invokeStatic java/lang/invoke/LambdaMetafactory.metafactory:(...)Ljava/lang/invoke/CallSite;
    Method arguments:
      #292 (I)I
      #296 REF_invokeStatic LambdaCapture.lambda$adder$1:(II)I
      #292 (I)I
```

The bootstrap method is `LambdaMetafactory.metafactory`, and `javac` passes it three arguments: the erased signature of the interface method, a method handle pointing at the implementation, and the signature the interface method should have for this lambda after generics are applied. For `IntUnaryOperator` the first and third are the same, `(I)I`. For a `Function<String, Integer>` they differ: `(Ljava/lang/Object;)Ljava/lang/Object;` and `(Ljava/lang/String;)Ljava/lang/Integer;`.

### Method references

A method reference usually needs no extra method at all. For `Math::abs` the implementation handle points straight at `java/lang/Math.abs:(I)I`, and for `String::length` at `java/lang/String.length:()I`. `javac` still generates a `lambda$` method for the cases the metafactory cannot handle directly, among them `super::method`, references to varargs methods that need their arguments packed into an array, array constructors such as `int[]::new`, and members the generated class could not access (`needsConversionToLambda` in `LambdaToMethod.java`).

A **bound** method reference, one with an expression before the `::`, captures the value of that expression. `lengthOf(String s)` returns `s::length`:

```text
static java.util.function.Supplier<java.lang.Integer> lengthOf(java.lang.String);
  Code:
     0: aload_0
     1: dup
     2: invokestatic  #24       // Method java/util/Objects.requireNonNull:(Ljava/lang/Object;)Ljava/lang/Object;
     5: pop
     6: invokedynamic #30,  0   // InvokeDynamic #4:get:(Ljava/lang/String;)Ljava/util/function/Supplier;
    11: areturn
```

The receiver is evaluated and checked for `null` before the function object is created, because the JLS requires a `NullPointerException` at that point (JLS 15.13.3). A section below shows why that matters.

## Linking: the first evaluation

`invokedynamic` is the one invocation instruction whose target is not named in the class file. The first time a particular `invokedynamic` instruction runs, the JVM resolves it by calling its bootstrap method, which returns a `CallSite` object. The `CallSite` is then bound to that instruction, and every later execution invokes the call site's target method handle directly (JVMS 6.5, `invokedynamic`, and JVMS 5.4.3.6). Each instruction is linked separately, so each lambda expression in the source is linked on its own first evaluation.

```mermaid
flowchart TD
    run(["invokedynamic for x -> x + n runs"]) --> linked{"already linked?"}
    linked -->|"yes"| target
    linked -->|"no, first time"| bsm["JVM calls the bootstrap method:<br/>LambdaMetafactory.metafactory(lookup, name,<br/>factory type, interface method type,<br/>implementation handle, instantiated type)"]
    bsm --> spin["InnerClassLambdaMetafactory writes the bytes of a class:<br/>final, implements IntUnaryOperator,<br/>one private final field per captured value"]
    spin --> define["Lookup.defineHiddenClass:<br/>a hidden class, nestmate of LambdaCapture"]
    define --> cap{"does the lambda capture anything?"}
    cap -->|no| one["CallSite whose target returns<br/>one instance, created now"]
    cap -->|yes| ctor["CallSite whose target calls the<br/>constructor with the captured values"]
    one --> bind["CallSite bound to this instruction"]
    ctor --> bind
    bind --> target["invoke the call site's target"]
    target --> obj(["a function object"])
```

The metafactory's work is in [`InnerClassLambdaMetafactory.java`](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/java.base/share/classes/java/lang/invoke/InnerClassLambdaMetafactory.java):

1. **It writes a class.** The class is `final` and synthetic, implements the functional interface, has a `private final` field named `arg$1`, `arg$2`, ... for each captured value, a private constructor that stores them, and the interface method, which passes the fields and its own arguments on to the implementation method.
2. **It defines the class as a hidden class** (JEP 371, JDK 15), through `Lookup.defineHiddenClass` with the options `NESTMATE` and `STRONG`. `NESTMATE` adds it to the nest of the class that contains the lambda, which lets it call the private `lambda$adder$1` directly (nest-based access, JEP 181). `STRONG` ties its lifetime to the class loader of that class, like an ordinary class.
3. **It builds the call site.** For a lambda that captures nothing it creates one instance immediately and returns a `ConstantCallSite` that always returns that instance. Otherwise it returns a `ConstantCallSite` whose target calls the constructor.

You can see the generated class by asking the JDK to write it to disk. In JDK 21 the system property is `jdk.invoke.LambdaMetafactory.dumpProxyClassFiles`, and the files go to a directory named `DUMP_LAMBDA_PROXY_CLASS_FILES`:

```bash
java -Djdk.invoke.LambdaMetafactory.dumpProxyClassFiles -cp out LambdaCapture
javap -c -p 'DUMP_LAMBDA_PROXY_CLASS_FILES/LambdaCapture$$Lambda.0x000001ba57000c40.class'
```

The suffix in the file name differs on every run. The class for `x -> x + n`:

```text
final class LambdaCapture$$Lambda implements java.util.function.IntUnaryOperator {
  private final int arg$1;

  private LambdaCapture$$Lambda(int);
    Code:
       0: aload_0
       1: invokespecial #13     // Method java/lang/Object."<init>":()V
       4: aload_0
       5: iload_1
       6: putfield      #15     // Field arg$1:I
       9: return

  public int applyAsInt(int);
    Code:
       0: aload_0
       1: getfield      #15     // Field arg$1:I
       4: iload_1
       5: invokestatic  #23     // Method LambdaCapture.lambda$adder$1:(II)I
       8: ireturn
}
```

```mermaid
flowchart LR
    call["op.applyAsInt(5)"] --> proxy["LambdaCapture$$Lambda/0x...<br/>applyAsInt(int x)"]
    field[("arg$1 = 10,<br/>the captured n")] -.-> proxy
    proxy -->|"invokestatic with arg$1, x"| body["LambdaCapture.lambda$adder$1(int n, int x):<br/>return x + n"]
```

The first part of the example prints the class of each function object, whether it is hidden, and its fields:

```text
1. The class behind each lambda
   x -> x * 2     LambdaCapture$$Lambda/0x000002a181000a08
                  hidden: true, fields: none
   x -> x + n     LambdaCapture$$Lambda/0x000002a181000c40
                  hidden: true, fields: int arg$1
   x -> x + base  LambdaCapture$$Lambda/0x000002a181001800
                  hidden: true, fields: LambdaCapture arg$1
   Math::abs      LambdaCapture$$Lambda/0x000002a181001a40
                  hidden: true, fields: none
   s::length      LambdaCapture$$Lambda/0x000002a181001c78
                  hidden: true, fields: String arg$1
   Class.forName("LambdaCapture$$Lambda/0x000002a181000a08") throws ClassNotFoundException
```

Each lambda expression and method reference gets a class of its own. The `/0x...` suffix marks a hidden class: `Class.getName` returns the name from its class file, then `/`, then a suffix the JVM chose. A hidden class cannot be found by name, through `Class.forName` or a class loader, and no other class can link against it (JEP 371). The lambda that reads `base` holds a reference to the `LambdaCapture` object it came from, in `arg$1`.

### What linking costs

[`LambdaLinkage.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/11-lambdas) times the first and second evaluation of four expressions, and counts the classes loaded or defined during each. The timings come from `System.nanoTime` around a single evaluation, so treat them as orders of magnitude. One run:

```text
Evaluating each expression for the first and the second time
   expression                   first evaluation    second evaluation
   a non-capturing lambda      1,451,000 ns    1 cl       1,400 ns    0 cl
   a capturing lambda            982,700 ns    1 cl       3,700 ns    0 cl
   a bound method reference      847,500 ns    1 cl       3,600 ns    0 cl
   an anonymous class          1,544,900 ns    1 cl         900 ns    0 cl
   (cl = classes loaded or defined during the evaluation)
```

Reading it:

- The first evaluation of each lambda expression defined exactly one class and took close to a millisecond: the bootstrap method generated the bytes, and the JVM defined, linked and initialised the class. The second evaluation of the same expression took a few microseconds or less.
- The anonymous class's first evaluation loads `LambdaLinkage$1.class` from the class path. It also took over a millisecond on most runs, and varied the most: on the first run after compiling, it took over 20 ms on this machine. Neither form is free on first use.
- With `-Xlog:class+load`, each generated class appears as it is defined, for example `LambdaLinkage$$Lambda/0x000001c863001800 source: LambdaLinkage`.

For a long-running service this is a startup cost, paid once per lambda expression that actually runs. With a CDS archive created for the application, generated lambda classes can be stored in the archive and loaded from it instead of being generated again (`spinInnerClass` in `InnerClassLambdaMetafactory.java`).

## Capture: one object or many

The JLS leaves open whether evaluating a lambda expression creates a new object or returns an existing one (JLS 15.27.4, and the same for method references in JLS 15.13.3), and it warns that the identity of the result is unpredictable. The second part of `LambdaCapture` calls each factory method three times and counts the distinct objects it gets back:

```text
2. Distinct objects from evaluating the same expression three times
   x -> x * 2      3 evaluations -> 1 distinct object(s)
   x -> x + n      3 evaluations -> 3 distinct object(s)
   String::length  3 evaluations -> 1 distinct object(s)
   s::length       3 evaluations -> 3 distinct object(s)
```

This follows from the call sites above. In OpenJDK 21 a lambda or method reference that captures nothing is one object per expression, created when the call site is linked. One that captures something allocates a new object on every evaluation, holding the captured values, unless the JIT's escape analysis (chapter 2) can show that the object never leaves the compiled method and removes the allocation.

What is captured is a **value**, copied into a field when the function object is created. That is why the JLS only lets a lambda use a local variable that is final or effectively final, one that is never assigned after its initialisation (JLS 6.5.6.1): if the variable could change later, the copy in the field would silently disagree with it. The usual workaround, an `AtomicInteger` or a one-element array, works because the value copied is a reference to a shared object, which both sides can then modify.

Inside a lambda body, `this` means the enclosing instance, not the function object (JLS 15.27.2). A lambda that uses `this`, or any instance field or method, captures the enclosing object, as `x -> x + base` did. The function object then keeps that object reachable for as long as it is itself reachable: a lambda registered as a listener or stored in a cache keeps its whole enclosing object alive.

## Method references evaluate their receiver early

A lambda's body runs each time the function is called. A bound method reference evaluates its receiver expression once, when the reference itself is evaluated (JLS 15.13.3). The third part of the example shows both consequences:

```java
current = "short";
Supplier<Integer> reference = current::length;      // reads current now
Supplier<Integer> lambda = () -> current.length();  // reads current on every get()
current = "a much longer string";
```

```text
3. When the receiver of a method reference is evaluated
   current::length          get() = 5
   () -> current.length()   get() = 20
   missing::length          NullPointerException when the reference is evaluated
   () -> missing.length()   created; NullPointerException only from get()
```

`current::length` captured the string that `current` referred to at that moment, so it still returns the length of `"short"`. The lambda reads the static field each time it runs. (A static field is not captured at all; the body simply reads it.) With a `null` receiver the method reference fails immediately, through the `Objects.requireNonNull` call `javac` placed before the `invokedynamic`, while the lambda fails only when it is called.

## Lambdas in stack traces

The fourth part of the example prints the stack from inside a lambda body:

```text
4. The stack seen from inside a lambda (frames of this program only)
   at LambdaCapture.lambda$main$5(LambdaCapture.java:102)
   at LambdaCapture.main(LambdaCapture.java:108)
```

The body appears under its `lambda$` name, with the line number of the source line in the lambda. The frame of the generated class's `run` method, which sits between the two, is missing: frames of hidden classes are left out of printed stack traces, `Throwable.getStackTrace()` and `Thread.getStackTrace()`, and `StackWalker` includes them only with its `SHOW_HIDDEN_FRAMES` option (JEP 371). HotSpot marks every method of a hidden class as hidden when it parses the class ([`classFileParser.cpp`](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/hotspot/share/classfile/classFileParser.cpp)). The diagnostic flag `ShowHiddenFrames` brings them back:

```text
$ java -XX:+UnlockDiagnosticVMOptions -XX:+ShowHiddenFrames -cp out LambdaCapture
...
   at LambdaCapture.lambda$main$5(LambdaCapture.java:102)
   at LambdaCapture$$Lambda/0x000002448f005890.run(Unknown Source)
   at LambdaCapture.main(LambdaCapture.java:108)
```

In a real stack trace, a `lambda$process$3` frame means "a lambda written inside the method `process`"; the line number points to the line of the body. A stream pipeline adds frames of its own between your lambda and the code that started the stream, such as `ReferencePipeline` and `Spliterator` methods.

### Serializable lambdas

A lambda whose target type is `Serializable`, such as one cast to `Runnable & Serializable`, is linked through `LambdaMetafactory.altMetafactory` with `FLAG_SERIALIZABLE`. Its serialised form is a `SerializedLambda` that names the capturing class, the implementation method and the captured values, and the capturing class gets a synthetic `$deserializeLambda$` method that recreates the object on the way back in ([`SerializedLambda` API documentation](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/invoke/SerializedLambda.html)). Because that form names a synthetic method chosen by the compiler, it depends on how the capturing class was compiled, as the serialised form of an inner class does. The [Java Tutorials](https://docs.oracle.com/javase/tutorial/java/javaOO/lambdaexpressions.html#serialization) call serialising lambdas, like inner classes, strongly discouraged.

## Common misconceptions

- **"A lambda is compiled to an anonymous inner class."** `javac` writes a private `lambda$` method and an `invokedynamic` instruction. The class that implements the interface is generated at run time, on the first evaluation, as a hidden class, and no class file for it exists.
- **"Every evaluation of a lambda allocates an object."** In OpenJDK 21 a lambda or method reference that captures nothing evaluates to the same object every time. One that captures values allocates a new object per evaluation, unless escape analysis removes it. The JLS allows either, so code must not depend on identity.
- **"A lambda captures variables."** It captures values, copied when the function object is created. That is why captured local variables must be effectively final.
- **"`obj::method` is the same as `x -> obj.method(x)`."** The method reference evaluates `obj` once, when the reference is created, and throws `NullPointerException` at that point if it is `null`. The lambda evaluates `obj` each time it runs.
- **"`this` inside a lambda is the lambda."** It is the enclosing instance. Using it, or any instance member, makes the lambda capture the enclosing object and keep it reachable.
- **"Lambdas are free; anonymous classes are expensive."** Both cost something on first use: a lambda expression is linked and its class generated the first time it is evaluated, about a millisecond each in the run above. After that, both are ordinary objects with an ordinary interface call.

## Check yourself

**1. Inside a loop, `items.forEach(x -> System.out.println(x))` and `items.forEach(x -> sb.append(x))` both run a million times. Which one allocates a new function object on each iteration, and why?**

<details markdown="1">
<summary>Answer</summary>

The second. It captures the local variable `sb`, so its call site calls the constructor of the generated class with the current value of `sb` each time. The first captures nothing, so in OpenJDK 21 its call site returns the one instance created when it was linked. (Even the second may avoid the allocation if the JIT inlines `forEach` and escape analysis proves the object does not escape.)

</details>

**2. Why does `int count = 0; list.forEach(x -> count++);` not compile, while the same code with `AtomicInteger count` does?**

<details markdown="1">
<summary>Answer</summary>

The lambda gets a copy of `count`'s value in a field of the function object when it is created. If the local variable could change, the copy and the variable would disagree, so the JLS requires captured local variables to be final or effectively final (JLS 6.5.6.1), and `count++` makes it neither. With `AtomicInteger`, the value copied is a reference to one shared object, which never changes; the object it points to is what gets incremented.

</details>

**3. `Runnable close = connection::close;` is written when `connection` is `null`, and the `Runnable` is only run later. When is the `NullPointerException` thrown? And with `() -> connection.close()`?**

<details markdown="1">
<summary>Answer</summary>

With the method reference, immediately, when the reference is evaluated: the receiver is evaluated and checked first (JLS 15.13.3), and `javac` emits `Objects.requireNonNull` before the `invokedynamic`. With the lambda, only when `run()` is called, because the body reads `connection` each time it runs (and `connection` must then be effectively final).

</details>

**4. A lambda in a request handler is evaluated for the first time on the first request after startup. Why is that evaluation slower than the next ones, and does it happen once per lambda or once per program?**

<details markdown="1">
<summary>Answer</summary>

The first execution of its `invokedynamic` instruction calls the bootstrap method, which generates a class, defines it as a hidden class and builds a call site; later executions just invoke the linked call site. Linking happens per `invokedynamic` instruction (JVMS 6.5), so each lambda expression pays it once, on its own first evaluation.

</details>

**5. Is it safe to use lambdas as keys in a `HashMap`, or to `synchronize` on one?**

<details markdown="1">
<summary>Answer</summary>

No. The generated classes do not override `equals` or `hashCode`, so equality is identity, and the identity of the result of evaluating a lambda expression is unspecified (JLS 15.27.4): two evaluations of the same expression may or may not produce the same object, and this differs between capturing and non-capturing lambdas and could differ between JDK versions. Use an explicit key or lock object.

</details>

## What next

Chapter 12, [How Java records, sealed types and pattern switch work internally](12-records-sealed-and-pattern-switch.md), covers the next set of language features that compile to `invokedynamic`.

## References

- [The Java Language Specification, Java SE 21, section 15.27: Lambda Expressions](https://docs.oracle.com/javase/specs/jls/se21/html/jls-15.html#jls-15.27) (sections [15.27.2: Lambda Body](https://docs.oracle.com/javase/specs/jls/se21/html/jls-15.html#jls-15.27.2) and [15.27.4: Run-Time Evaluation of Lambda Expressions](https://docs.oracle.com/javase/specs/jls/se21/html/jls-15.html#jls-15.27.4))
- [The Java Language Specification, Java SE 21, section 15.13.3: Run-Time Evaluation of Method References](https://docs.oracle.com/javase/specs/jls/se21/html/jls-15.html#jls-15.13.3)
- [The Java Language Specification, Java SE 21, section 6.5.6.1: Simple Expression Names (final or effectively final)](https://docs.oracle.com/javase/specs/jls/se21/html/jls-6.html#jls-6.5.6.1)
- [The Java Virtual Machine Specification, Java SE 21, `invokedynamic`](https://docs.oracle.com/javase/specs/jvms/se21/html/jvms-6.html#jvms-6.5.invokedynamic)
- [The Java Virtual Machine Specification, Java SE 21, section 5.4.3.6: Dynamically-Computed Constant and Call Site Resolution](https://docs.oracle.com/javase/specs/jvms/se21/html/jvms-5.html#jvms-5.4.3.6)
- [The Java Virtual Machine Specification, Java SE 21, section 4.7.23: The BootstrapMethods Attribute](https://docs.oracle.com/javase/specs/jvms/se21/html/jvms-4.html#jvms-4.7.23)
- [JEP 371: Hidden Classes](https://openjdk.org/jeps/371)
- [JEP 181: Nest-Based Access Control](https://openjdk.org/jeps/181)
- [`LambdaMetafactory` API documentation, JDK 21 (linkage, capture and invocation; `altMetafactory`)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/invoke/LambdaMetafactory.html)
- [`MethodHandles.Lookup` API documentation, JDK 21 (`defineHiddenClass`, `ClassOption`)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/invoke/MethodHandles.Lookup.html)
- [`SerializedLambda` API documentation, JDK 21](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/invoke/SerializedLambda.html)
- [The Java Tutorials: Lambda Expressions (serialization)](https://docs.oracle.com/javase/tutorial/java/javaOO/lambdaexpressions.html#serialization)
- [Translation of Lambda Expressions, Brian Goetz (the design of the `javac` translation)](https://cr.openjdk.org/~briangoetz/lambda/lambda-translation.html)
- [`LambdaToMethod.java` source, OpenJDK 21 (`lambda$` method names and flags, `needsConversionToLambda`)](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/jdk.compiler/share/classes/com/sun/tools/javac/comp/LambdaToMethod.java)
- [`InnerClassLambdaMetafactory.java` source, OpenJDK 21 (generated class, call sites, `dumpProxyClassFiles`)](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/java.base/share/classes/java/lang/invoke/InnerClassLambdaMetafactory.java)
- [`classFileParser.cpp` source, OpenJDK 21 (methods of hidden classes marked hidden)](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/hotspot/share/classfile/classFileParser.cpp)
- [`globals.hpp` source, OpenJDK 21 (`ShowHiddenFrames`)](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/hotspot/share/runtime/globals.hpp)
