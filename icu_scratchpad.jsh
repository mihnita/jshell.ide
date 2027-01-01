//DEPS com.ibm.icu:icu4j:79.1

import java.util.*;
import com.ibm.icu.text.*;
import com.ibm.icu.util.*;
import java.io.Console;
import java.nio.charset.Charset;

System.out.println("Using ICU v" + VersionInfo.ICU_VERSION.getVersionString(1,4));

Scanner input = new Scanner(System.in);
System.out.print("first: ");
var x = input.nextDouble();
System.out.print("second: ");
var y = input.nextDouble();
System.out.println("results");
System.out.printf("   %f + %f = %f%n", x, y, x + y);
System.out.printf("   %f - %f = %f%n", x, y, x - y);
System.out.printf("   %f * %f = %f%n", x, y, x * y);
System.out.printf("   %f / %f = %f%n", x, y, x / y);
System.out.printf("   %f ^ %f = %f%n", x, y, Math.pow(x,y));

System.out.println("DONE");
