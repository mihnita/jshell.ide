//DEPS com.ibm.icu:icu4j:79.1

import java.util.*;
import com.ibm.icu.text.*;
import com.ibm.icu.util.*;
import java.io.Console;
import java.nio.charset.Charset;

String [] propNames = {
   "file.encoding",
   "sun.jnu.encoding", // encoding or decoding filename paths
   "stdin.encoding", // standard input stream (System.out) and in the java.io.Console API
   "stdout.encoding", // standard output stream (System.out) and in the java.io.Console API
   "stderr.encoding", // standard error stream (System.err), and in the java.io.Console API
   "sun.stdin.encoding", // standard input stream (System.out) and in the java.io.Console API
   "sun.stdout.encoding", // standard output stream (System.out) and in the java.io.Console API
   "sun.stderr.encoding", // standard error stream (System.err), and in the java.io.Console API
   "native.encoding" // jdk >= 18
};

System.out.println("Using ICU v" + VersionInfo.ICU_VERSION.getVersionString(1,4));
System.out.printf("JDK %s: %s %s, %s%n%n",
    System.getProperty("java.specification.version"), // 27
    System.getProperty("java.vm.vendor"), // Eclipse Adoptium
    System.getProperty("java.vendor.version"), // Temurin-27.0.1.1+4
    System.getProperty("java.version.date") // 2026-11-17
);

for (var propName : propNames) {
    System.out.printf("Property %-19s : %s%n", propName, System.getProperty(propName));
}

System.out.printf("%-28s : %s%n", "Charset.defaultCharset()", Charset.defaultCharset());
System.out.printf("%-28s : %s%n", "System.console().charset()", System.console().charset());

System.out.println();
System.out.println("DONE!");

var props = System.getProperties();
var keys = new TreeSet<>(props.stringPropertyNames());
// Collections.sort(k);
// keys.forEach(k -> System.out.println(k + " = " + props.get(k)));

// System.getProperties().forEach((k,v) -> System.out.println(k + "=" + v));

/*
file.encoding = UTF-8
native.encoding = Cp1252
stderr.encoding = cp437
stdin.encoding = cp437
stdout.encoding = cp437
sun.jnu.encoding = Cp1252

java.class.version = 71.0
java.runtime.version = 27.0.1.1+4
java.specification.version = 27
java.vendor.version = Temurin-27.0.1.1+4
java.version = 27.0.1.1
java.version.date = 2026-11-17
java.vm.vendor = Eclipse Adoptium
java.vm.version = 27.0.1.1+4
*/