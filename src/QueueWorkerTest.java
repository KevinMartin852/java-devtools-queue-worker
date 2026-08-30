public final class QueueWorkerTest {
  public static void main(String[] args) {
    QueueWorker worker = new QueueWorker(null, 2);
    if (!worker.allowNext() || !worker.allowNext() || worker.allowNext()) throw new AssertionError("limit decision changed");
    System.out.println("rate limit decision: PASS");
  }
}
