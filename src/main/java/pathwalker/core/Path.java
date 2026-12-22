package pathwalker.core;

import java.util.List;

/**
 * @param steps    positions in order, beginning with the start
 * @param complete true when the last step is at the goal, false when it is only the closest point found
 */
public record Path(List<Step> steps, boolean complete) {
    public Pos end() {
        return steps.get(steps.size() - 1).pos();
    }
}
