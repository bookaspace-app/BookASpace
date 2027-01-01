import app.bookaspace.platform.HealthTests;
public class HealthProbe {
  public static void main(String[] args) throws Exception {
    HealthTests test = new HealthTests();
    try {
      HealthTests.class.getMethod("Health is healthy without signing in").invoke(test);
      System.out.println("HEALTH PASSED");
    } finally {
      test.close();
    }
  }
}
