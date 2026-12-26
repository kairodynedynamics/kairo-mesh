# The public build writes no log lines: deliveries, peers and addresses are nobody else's business.
-assumenosideeffects class android.util.Log { public static int v(...); public static int d(...); public static int i(...); }
