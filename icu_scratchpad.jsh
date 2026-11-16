//DEPS com.ibm.icu:icu4j:79.1

import java.util.*;
import com.ibm.icu.text.*;
import com.ibm.icu.util.*;

for (var l : ULocale.getAvailableLocales()) {
  if (l.getLanguage().equals("zh")) {
    var now = new Date();
    var df = DateFormat.getInstanceForSkeleton("EEEEyMMMMdjms", l);
    System.out.printf("%-12s :: %s%n", l.toLanguageTag(), df.format(now));
  }
}

System.out.println("DONE!");
