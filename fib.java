/**
 * 斐波那契数列：递归版 + 迭代版，并在 main 里做自测。
 * 运行：java fib.java
 */
public class fib {

    /** 递归版：n = 0 返回 0，n = 1 返回 1。仅用于对照教学，n 大时会指数级变慢。 */
    static long fibRecursive(int n) {
        if (n < 0) {
            throw new IllegalArgumentException("n 不能为负数: " + n);
        }
        if (n < 2) {
            return n;
        }
        return fibRecursive(n - 1) + fibRecursive(n - 2);
    }

    /** 迭代版：O(n) 时间、O(1) 空间。 */
    static long fibIterative(int n) {
        if (n < 0) {
            throw new IllegalArgumentException("n 不能为负数: " + n);
        }
        long prev = 0;
        long curr = 1;
        for (int i = 0; i < n; i++) {
            long next = prev + curr;
            prev = curr;
            curr = next;
        }
        return prev;
    }

    // ---- 自测 ----

    private static int passed = 0;
    private static int failed = 0;

    private static void check(String name, long actual, long expected) {
        if (actual == expected) {
            passed++;
            System.out.printf("  PASS  %-28s = %d%n", name, actual);
        } else {
            failed++;
            System.out.printf("  FAIL  %-28s 期望 %d, 实际 %d%n", name, expected, actual);
        }
    }

    private static void checkThrows(String name, Runnable action) {
        try {
            action.run();
            failed++;
            System.out.printf("  FAIL  %-28s 期望抛异常，但没有抛%n", name);
        } catch (IllegalArgumentException e) {
            passed++;
            System.out.printf("  PASS  %-28s 抛出 IllegalArgumentException%n", name);
        }
    }

    public static void main(String[] args) {
        System.out.println("[1] 递归版前 11 项 (fib 0..10)");
        long[] expected = {0, 1, 1, 2, 3, 5, 8, 13, 21, 34, 55};
        for (int n = 0; n < expected.length; n++) {
            check("fibRecursive(" + n + ")", fibRecursive(n), expected[n]);
        }

        System.out.println("[2] 迭代版同样前 11 项");
        for (int n = 0; n < expected.length; n++) {
            check("fibIterative(" + n + ")", fibIterative(n), expected[n]);
        }

        System.out.println("[3] 两版结果互相一致 (0..30)");
        boolean same = true;
        for (int n = 0; n <= 30; n++) {
            if (fibRecursive(n) != fibIterative(n)) {
                same = false;
                break;
            }
        }
        check("recursive == iterative(0..30)", same ? 1 : 0, 1);

        System.out.println("[4] 较大值的边界");
        check("fibIterative(50)", fibIterative(50), 12586269025L);
        check("fibIterative(92)", fibIterative(92), 7540113804746346429L);

        System.out.println("[5] 非法输入");
        checkThrows("fibRecursive(-1)", () -> fibRecursive(-1));
        checkThrows("fibIterative(-1)", () -> fibIterative(-1));

        System.out.println();
        System.out.printf("测试结果: %d 通过, %d 失败%n", passed, failed);
        if (failed > 0) {
            System.exit(1);
        }
    }
}
