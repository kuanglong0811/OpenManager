# What the plugins whose code runs in the app use of its libraries, and the app does not.
# Written by tools/mcp/check.py --rules, that also checks each APK.

# This part is written by hand: what the MCP plugin and the screen of native libraries share, the
# bridge to the plugin r2-decompiler and what it answers.
-keep class me.zhanghai.android.files.viewer.elf.R2* { public *; }
-keep class me.zhanghai.android.files.viewer.elf.So* { public *; }
# The columns of the music plugin say where to stop: it is the library that calls what they override.
-keep class androidx.recyclerview.widget.SnapHelper { *; }
-keep class androidx.recyclerview.widget.LinearSnapHelper { *; }

# From here on, what --rules writes.

-keep class androidx.recyclerview.widget.GridLayoutManager {
    <init>(android.content.Context, int, int, boolean);
}
-keep class androidx.recyclerview.widget.LinearLayoutManager {
    void setRecycleChildrenOnDetach(boolean);
}
-keep class kotlin.collections.ArraysKt* {
    byte[] copyOfRange(byte[], int, int);
    java.util.List drop(java.lang.Object[], int);
    java.lang.Integer getOrNull(int[], int);
    java.lang.String joinToString$default(byte[], java.lang.CharSequence, java.lang.CharSequence, java.lang.CharSequence, int, java.lang.CharSequence, kotlin.jvm.functions.Function1, int, java.lang.Object);
    java.lang.String joinToString$default(java.lang.Object[], java.lang.CharSequence, java.lang.CharSequence, java.lang.CharSequence, int, java.lang.CharSequence, kotlin.jvm.functions.Function1, int, java.lang.Object);
    byte[] plus(byte[], byte[]);
    java.util.List take(byte[], int);
    java.util.List toList(java.lang.Object[]);
}
-keep class kotlin.collections.CollectionsKt* {
    boolean addAll(java.util.Collection, java.lang.Iterable);
    java.util.List asReversed(java.util.List);
    double averageOfLong(java.lang.Iterable);
    int collectionSizeOrDefault(java.lang.Iterable, int);
    boolean contains(java.lang.Iterable, java.lang.Object);
    java.util.List drop(java.lang.Iterable, int);
    java.util.List emptyList();
    java.lang.Object first(java.lang.Iterable);
    java.lang.Object first(java.util.List);
    java.lang.Object firstOrNull(java.util.List);
    java.lang.Object getOrNull(java.util.List, int);
    java.util.Iterator iterator(java.util.Enumeration);
    java.lang.String joinToString$default(java.lang.Iterable, java.lang.CharSequence, java.lang.CharSequence, java.lang.CharSequence, int, java.lang.CharSequence, kotlin.jvm.functions.Function1, int, java.lang.Object);
    java.lang.Object last(java.util.List);
    java.util.List listOf(java.lang.Object);
    java.util.List listOf(java.lang.Object[]);
    java.lang.Double maxOrNull(java.lang.Iterable);
    java.util.List plus(java.util.Collection, java.lang.Iterable);
    java.util.List plus(java.util.Collection, java.lang.Object);
    java.util.List shuffled(java.lang.Iterable);
    java.lang.Object single(java.util.List);
    java.util.List sorted(java.lang.Iterable);
    java.util.List sortedWith(java.lang.Iterable, java.util.Comparator);
    java.util.List take(java.lang.Iterable, int);
    java.util.List takeLast(java.util.List, int);
    void throwCountOverflow();
    void throwIndexOverflow();
    java.util.List toList(java.lang.Iterable);
    java.util.List toMutableList(java.util.Collection);
}
-keep class kotlin.collections.MapsKt* {
    java.lang.Object getValue(java.util.Map, java.lang.Object);
    int mapCapacity(int);
    java.util.Map mapOf(kotlin.Pair[]);
}
-keep class kotlin.collections.SetsKt* {
    java.util.Set emptySet();
    java.util.Set setOf(java.lang.Object);
    java.util.Set setOf(java.lang.Object[]);
}
-keep class kotlin.comparisons.ComparisonsKt* {
    java.util.Comparator compareBy(kotlin.jvm.functions.Function1[]);
    int compareValues(java.lang.Comparable, java.lang.Comparable);
}
-keep class kotlin.coroutines.ContinuationKt* {
    void startCoroutine(kotlin.jvm.functions.Function1, kotlin.coroutines.Continuation);
}
-keep class kotlin.coroutines.intrinsics.IntrinsicsKt* {
    java.lang.Object getCOROUTINE_SUSPENDED();
}
-keep class kotlin.io.FilesKt* {
    void appendText$default(java.io.File, java.lang.String, java.nio.charset.Charset, int, java.lang.Object);
    java.io.File copyTo$default(java.io.File, java.io.File, boolean, int, int, java.lang.Object);
    boolean deleteRecursively(java.io.File);
    void forEachLine$default(java.io.File, java.nio.charset.Charset, kotlin.jvm.functions.Function1, int, java.lang.Object);
    java.lang.String getExtension(java.io.File);
    byte[] readBytes(java.io.File);
    java.util.List readLines$default(java.io.File, java.nio.charset.Charset, int, java.lang.Object);
    java.lang.String readText$default(java.io.File, java.nio.charset.Charset, int, java.lang.Object);
    void writeBytes(java.io.File, byte[]);
    void writeText$default(java.io.File, java.lang.String, java.nio.charset.Charset, int, java.lang.Object);
}
-keep class kotlin.io.encoding.Base64$Default {
}
-keep class kotlin.io.encoding.Base64 {
    kotlin.io.encoding.Base64$Default Default;
    byte[] decode$default(kotlin.io.encoding.Base64, java.lang.CharSequence, int, int, int, java.lang.Object);
    java.lang.String encode$default(kotlin.io.encoding.Base64, byte[], int, int, int, java.lang.Object);
}
-keep class kotlin.jvm.internal.Intrinsics {
    void checkNotNull(java.lang.Object);
    void checkNotNull(java.lang.Object, java.lang.String);
    void checkNotNullExpressionValue(java.lang.Object, java.lang.String);
    void checkNotNullParameter(java.lang.Object, java.lang.String);
}
-keep class kotlin.ranges.IntRange {
    boolean contains(int);
}
-keep class kotlin.ranges.RangesKt* {
    int coerceAtLeast(int, int);
    long coerceAtLeast(long, long);
    int coerceIn(int, int, int);
    long coerceIn(long, long, long);
    kotlin.ranges.IntRange until(int, int);
}
-keep class kotlin.sequences.SequencesKt* {
    kotlin.sequences.Sequence asSequence(java.util.Iterator);
    kotlin.sequences.Sequence filter(kotlin.sequences.Sequence, kotlin.jvm.functions.Function1);
    kotlin.sequences.Sequence generateSequence(java.lang.Object, kotlin.jvm.functions.Function1);
    kotlin.sequences.Sequence map(kotlin.sequences.Sequence, kotlin.jvm.functions.Function1);
    kotlin.sequences.Sequence sortedWith(kotlin.sequences.Sequence, java.util.Comparator);
    java.util.List toList(kotlin.sequences.Sequence);
}
-keep class kotlin.text.CharsKt* {
    int checkRadix(int);
    boolean isWhitespace(char);
}
-keep class kotlin.text.StringsKt* {
    boolean contains(java.lang.CharSequence, java.lang.CharSequence, boolean);
    boolean contains$default(java.lang.CharSequence, char, boolean, int, java.lang.Object);
    boolean contains$default(java.lang.CharSequence, java.lang.CharSequence, boolean, int, java.lang.Object);
    boolean endsWith(java.lang.String, java.lang.String, boolean);
    boolean endsWith$default(java.lang.String, java.lang.String, boolean, int, java.lang.Object);
    boolean equals(java.lang.String, java.lang.String, boolean);
    int indexOf$default(java.lang.CharSequence, char, int, boolean, int, java.lang.Object);
    int indexOf$default(java.lang.CharSequence, java.lang.String, int, boolean, int, java.lang.Object);
    boolean isBlank(java.lang.CharSequence);
    int lastIndexOf$default(java.lang.CharSequence, char, int, boolean, int, java.lang.Object);
    int lastIndexOf$default(java.lang.CharSequence, java.lang.String, int, boolean, int, java.lang.Object);
    kotlin.sequences.Sequence lineSequence(java.lang.CharSequence);
    java.util.List lines(java.lang.CharSequence);
    java.lang.String removePrefix(java.lang.String, java.lang.CharSequence);
    java.lang.CharSequence removeSuffix(java.lang.CharSequence, java.lang.CharSequence);
    java.lang.String replace$default(java.lang.String, char, char, boolean, int, java.lang.Object);
    java.lang.String replace$default(java.lang.String, java.lang.String, java.lang.String, boolean, int, java.lang.Object);
    java.util.List split$default(java.lang.CharSequence, char[], boolean, int, int, java.lang.Object);
    java.util.List split$default(java.lang.CharSequence, java.lang.String[], boolean, int, int, java.lang.Object);
    boolean startsWith(java.lang.String, java.lang.String, boolean);
    boolean startsWith$default(java.lang.String, java.lang.String, boolean, int, java.lang.Object);
    java.lang.String substringAfter(java.lang.String, java.lang.String, java.lang.String);
    java.lang.String substringAfter$default(java.lang.String, char, java.lang.String, int, java.lang.Object);
    java.lang.String substringBefore(java.lang.String, java.lang.String, java.lang.String);
    java.lang.String substringBefore$default(java.lang.String, char, java.lang.String, int, java.lang.Object);
    java.lang.String take(java.lang.String, int);
    java.lang.String takeLast(java.lang.String, int);
    java.lang.Integer toIntOrNull(java.lang.String);
    java.lang.Integer toIntOrNull(java.lang.String, int);
    java.lang.Long toLongOrNull(java.lang.String);
    java.lang.Long toLongOrNull(java.lang.String, int);
    java.lang.CharSequence trim(java.lang.CharSequence);
    java.lang.String trim(java.lang.String, char[]);
}
