//DEPS com.ibm.icu:icu4j:79.1

import java.util.*;
import com.ibm.icu.text.*;
import com.ibm.icu.util.*;

System.out.println("Using ICU v" + VersionInfo.ICU_VERSION.getVersionString(1,4));
System.out.println();

for (var l : ULocale.getAvailableLocales()) {
  if (l.getLanguage().equals("ff")) {
    var now = new Date();
    var df = DateFormat.getInstanceForSkeleton("EEEEyMMMMdjms", l);
    System.out.printf("%-12s :: %s%n", l.toLanguageTag(), df.format(now));
  }
}

System.out.println();
System.out.println("DONE!");
