import dev.pgrazor.GamepadInput;

public final class GamepadInputTest {
    public static void main(String[] args) {
        double[] zero = GamepadInput.applyDeadzone(0.0, 0.0);
        if (zero[0] != 0.0 || zero[1] != 0.0) throw new AssertionError("zero not zeroed");
        double[] small = GamepadInput.applyDeadzone(0.1, 0.0);
        if (small[0] != 0.0 || small[1] != 0.0) throw new AssertionError("deadzone not applied");
        double[] full = GamepadInput.applyDeadzone(1.0, 0.0);
        if (Math.abs(full[0] - 1.0) > 1e-9 || full[1] != 0.0) throw new AssertionError("full deflection wrong");
        double[] alias = GamepadInput.deadzone(0.0, 1.0);
        if (Math.abs(alias[1] - 1.0) > 1e-9) throw new AssertionError("alias wrong");
        System.out.println("GamepadInputTest OK");
    }
}