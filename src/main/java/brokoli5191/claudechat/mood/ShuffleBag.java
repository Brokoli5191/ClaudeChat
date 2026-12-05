package brokoli5191.claudechat.mood;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.random.RandomGenerator;

/**
 * Hands out every item once per pass in random order (spec 3.4). A new pass never starts with
 * the item that ended the previous one. Thread-safe.
 */
public final class ShuffleBag<T> {

    private final List<T> items;
    private final RandomGenerator random;
    private List<T> bag = List.of();
    private int position;
    private T last;
    private boolean hasLast;

    public ShuffleBag(List<T> items, RandomGenerator random) {
        this.items = List.copyOf(items);
        this.random = random;
    }

    public boolean isEmpty() {
        return items.isEmpty();
    }

    /** The next item. Throws if the bag has no items at all. */
    public synchronized T next() {
        if (items.isEmpty()) throw new IllegalStateException("empty bag");
        if (position >= bag.size()) refill();
        T item = bag.get(position++);
        last = item;
        hasLast = true;
        return item;
    }

    private void refill() {
        List<T> fresh = new ArrayList<>(items);
        Collections.shuffle(fresh, random);
        if (hasLast && fresh.size() > 1 && fresh.get(0).equals(last)) {
            List<Integer> others = new ArrayList<>();
            for (int i = 1; i < fresh.size(); i++) {
                if (!fresh.get(i).equals(last)) others.add(i);
            }
            if (!others.isEmpty()) {
                Collections.swap(fresh, 0, others.get(random.nextInt(others.size())));
            }
        }
        bag = fresh;
        position = 0;
    }
}
