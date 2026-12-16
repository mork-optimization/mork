package es.urjc.etsii.grafo.util.collections;

import java.util.*;
import java.util.function.IntConsumer;

/**
 * Mutable set of integers in {@code [0, capacity)}, iterated in ascending order.
 * Capacity is fixed. Membership, size and single-bit changes take constant time.
 * Unused high bits of the last word are always zero.
 *
 * <p>Indexed operations throw {@link IndexOutOfBoundsException} outside the domain.
 * Forward scans accept the exclusive upper bound and backward scans accept -1.
 * Ranges are half-open and may be empty at either end. The collection methods
 * compare members independently of capacity. Named binary bitwise operations
 * require equal capacities and throw {@link IllegalArgumentException} on mismatch.
 *
 * <p>This class is not thread-safe. Streams bind on first traversal, split or size
 * query. During iteration, only the iterator's own {@code remove()} is supported.
 */
public final class BitSet extends AbstractSet<Integer> {
    private static final int WORD_SHIFT = 6;
    private final long[] words;
    private final int capacity;
    private int size;

    /** Creates an empty set. A negative capacity throws {@link NegativeArraySizeException}. */
    public BitSet(int capacity) {
        if (capacity < 0) {
            throw new NegativeArraySizeException("Negative capacity: " + capacity);
        }
        this.capacity = capacity;
        this.words = new long[Math.ceilDiv(capacity, Long.SIZE)];
    }

    /** Copies both the capacity and the members, with independent storage. */
    public BitSet(BitSet other) {
        this.capacity = other.capacity;
        this.words = other.words.clone();
        this.size = other.size;
    }

    /**
     * Copies the members into a set of the requested capacity.
     * @throws IndexOutOfBoundsException if a member is outside the requested domain
     */
    public BitSet(int capacity, Collection<Integer> members) {
        this(capacity);
        if (members instanceof BitSet other) {
            int outside = firstOutsideDomain(other);
            if (outside >= 0) {
                throw new IndexOutOfBoundsException("Member " + outside + " outside [0, " + capacity + ")");
            }
            System.arraycopy(other.words, 0, words, 0, Math.min(words.length, other.words.length));
            size = other.size;
        } else {
            for (int member : members) {
                add(member);
            }
        }
    }

    private int firstOutsideDomain(BitSet other) {
        return other.capacity > capacity ? other.nextSetBit(capacity) : -1;
    }

    /** Returns a set containing the given numbers, each strictly below {@code capacity}. */
    public static BitSet of(int capacity, int... numbers) {
        var set = new BitSet(capacity);
        for (int number : numbers) {
            set.add(number);
        }
        return set;
    }

    /** Returns the exclusive upper bound for members. */
    public int getCapacity() {
        return capacity;
    }

    @Override
    public int size() {
        return size;
    }

    @Override
    public boolean isEmpty() {
        return size == 0;
    }

    @Override
    public BitSet clone() {
        return new BitSet(this);
    }

    // Java masks long shift distances to their low six bits, selecting the bit within a word.
    private static int wordIndex(int bit) {
        return bit >>> WORD_SHIFT;
    }

    /** Tests an index in the fixed domain. */
    public boolean get(int index) {
        Objects.checkIndex(index, capacity);
        return (words[wordIndex(index)] & (1L << index)) != 0;
    }

    /** Returns false for integers outside the domain. */
    public boolean contains(int value) {
        return value >= 0 && value < capacity && get(value);
    }

    @Override
    public boolean contains(Object value) {
        return value instanceof Integer n && contains(n.intValue());
    }

    /** Sets the indexed bit and returns whether it changed. */
    public boolean add(int index) {
        Objects.checkIndex(index, capacity);
        int i = wordIndex(index);
        long mask = 1L << index;
        if ((words[i] & mask) != 0) {
            return false;
        }
        words[i] |= mask;
        size++;
        return true;
    }

    /**
     * @throws IllegalArgumentException if the value is outside the domain
     * @throws NullPointerException if the value is null
     */
    @Override
    public boolean add(Integer value) {
        int n = value;
        if (n < 0 || n >= capacity) {
            throw invalidMember(n);
        }
        return add(n);
    }

    private IllegalArgumentException invalidMember(int n) {
        return new IllegalArgumentException("Member " + n + " outside [0, " + capacity + ")");
    }

    /** Clears the indexed bit and returns whether it changed. */
    public boolean remove(int index) {
        Objects.checkIndex(index, capacity);
        int i = wordIndex(index);
        long mask = 1L << index;
        if ((words[i] & mask) == 0) {
            return false;
        }
        words[i] &= ~mask;
        size--;
        return true;
    }

    @Override
    public boolean remove(Object value) {
        return value instanceof Integer n && n >= 0 && n < capacity && remove(n.intValue());
    }

    /** Toggles one bit. */
    public void flip(int index) {
        Objects.checkIndex(index, capacity);
        int i = wordIndex(index);
        long mask = 1L << index;
        size += (words[i] & mask) == 0 ? 1 : -1;
        words[i] ^= mask;
    }

    @Override
    public void clear() {
        if (size != 0) {
            Arrays.fill(words, 0);
            size = 0;
        }
    }

    /** Sets all bits in {@code [from, to)}. */
    public void add(int from, int to) {
        updateRange(from, to, Change.ADD);
    }

    /** Clears all bits in {@code [from, to)}. */
    public void remove(int from, int to) {
        updateRange(from, to, Change.REMOVE);
    }

    /** Toggles all bits in {@code [from, to)}. */
    public void flip(int from, int to) {
        updateRange(from, to, Change.FLIP);
    }

    private enum Change { ADD, REMOVE, FLIP }

    private void updateRange(int from, int to, Change change) {
        Objects.checkFromToIndex(from, to, capacity);
        if (from == to) {
            return;
        }
        int last = wordIndex(to - 1);
        long mask = -1L << from;
        for (int i = wordIndex(from); i <= last; i++) {
            if (i == last) {
                mask &= -1L >>> -to;
            }
            long word = words[i];
            long updated = switch (change) {
                case ADD -> word | mask;
                case REMOVE -> word & ~mask;
                case FLIP -> word ^ mask;
            };
            replaceWord(i, updated);
            mask = -1L;
        }
    }

    private void replaceWord(int i, long updated) {
        size += Long.bitCount(updated) - Long.bitCount(words[i]);
        words[i] = updated;
    }

    /**
     * Returns the first member at or after {@code from}, or -1 if there is none.
     * Starting at capacity ends the scan.
     * <pre>{@code
     * for (int i = set.nextSetBit(0); i >= 0; i = set.nextSetBit(i + 1)) {
     *     // use i
     * }
     * }</pre>
     */
    public int nextSetBit(int from) {
        return nextBit(from, false);
    }

    /** Returns the first clear index at or after {@code from}, or -1 if none exists or the start is capacity. */
    public int nextClearBit(int from) {
        return nextBit(from, true);
    }

    private int nextBit(int from, boolean clear) {
        if (from == capacity) {
            return -1;
        }
        Objects.checkIndex(from, capacity);
        if (clear ? size == capacity : size == 0) {
            return -1;
        }
        long invert = clear ? -1L : 0L;
        long mask = -1L << from;
        for (int i = wordIndex(from); i < words.length; i++) {
            long candidates = (words[i] ^ invert) & mask;
            if (candidates != 0) {
                int bit = i * Long.SIZE + Long.numberOfTrailingZeros(candidates);
                return bit < capacity ? bit : -1;
            }
            mask = -1L;
        }
        return -1;
    }

    /**
     * Returns the last member at or before {@code from}, or -1 if there is none.
     * Starting at -1 ends the scan.
     * <pre>{@code
     * for (int i = set.previousSetBit(set.getCapacity() - 1); i >= 0; i = set.previousSetBit(i - 1)) {
     *     // use i
     * }
     * }</pre>
     */
    public int previousSetBit(int from) {
        return previousBit(from, false);
    }

    /** Returns the last clear index at or before {@code from}, or -1 if none exists or the start is -1. */
    public int previousClearBit(int from) {
        return previousBit(from, true);
    }

    private int previousBit(int from, boolean clear) {
        if (from == -1) {
            return -1;
        }
        Objects.checkIndex(from, capacity);
        if (clear ? size == capacity : size == 0) {
            return -1;
        }
        long invert = clear ? -1L : 0L;
        long mask = -1L >>> -(from + 1);
        for (int i = wordIndex(from); i >= 0; i--) {
            long candidates = (words[i] ^ invert) & mask;
            if (candidates != 0) {
                return i * Long.SIZE + (Long.SIZE - 1 - Long.numberOfLeadingZeros(candidates));
            }
            mask = -1L;
        }
        return -1;
    }

    /**
     * Adds members in the fixed domain. If an insertion fails, earlier insertions may remain.
     * @throws IllegalArgumentException if a member is outside the domain
     */
    @Override
    public boolean addAll(Collection<? extends Integer> members) {
        if (!(members instanceof BitSet other)) {
            return super.addAll(members);
        }
        if (other == this || other.isEmpty()) {
            return false;
        }
        int outside = firstOutsideDomain(other);
        if (outside >= 0) {
            throw invalidMember(outside);
        }
        int added = 0;
        int common = Math.min(words.length, other.words.length);
        for (int i = 0; i < common; i++) {
            long mask = other.words[i];
            added += Long.bitCount(mask & ~words[i]);
            words[i] |= mask;
        }
        size += added;
        return added != 0;
    }

    @Override
    public boolean removeAll(Collection<?> members) {
        if (!(members instanceof BitSet other)) {
            return super.removeAll(members);
        }
        if (isEmpty() || other.isEmpty()) {
            return false;
        }
        if (other == this) {
            clear();
            return true;
        }
        int removed = 0;
        int common = Math.min(words.length, other.words.length);
        for (int i = 0; i < common; i++) {
            long mask = other.words[i];
            removed += Long.bitCount(words[i] & mask);
            words[i] &= ~mask;
        }
        size -= removed;
        return removed != 0;
    }

    @Override
    public boolean retainAll(Collection<?> members) {
        if (!(members instanceof BitSet other)) {
            return super.retainAll(members);
        }
        if (other == this || isEmpty()) {
            return false;
        }
        if (other.isEmpty()) {
            clear();
            return true;
        }
        int before = size;
        int common = Math.min(words.length, other.words.length);
        writeIntersection(this, other, common);
        Arrays.fill(words, common, words.length, 0L);
        return size != before;
    }

    @Override
    public boolean containsAll(Collection<?> members) {
        if (!(members instanceof BitSet other)) {
            return super.containsAll(members);
        }
        if (other == this || other.isEmpty()) {
            return true;
        }
        if (other.size > size) {
            return false;
        }
        int common = Math.min(words.length, other.words.length);
        for (int i = 0; i < common; i++) {
            if ((words[i] & other.words[i]) != other.words[i]) {
                return false;
            }
        }
        for (int i = common; i < other.words.length; i++) {
            if (other.words[i] != 0) {
                return false;
            }
        }
        return true;
    }

    private void requireSameCapacity(BitSet other) {
        if (capacity != other.capacity) {
            throw new IllegalArgumentException("Different capacities: " + capacity + " and " + other.capacity);
        }
    }

    /** Tests whether two sets of equal capacity share a member. */
    public boolean intersects(BitSet other) {
        requireSameCapacity(other);
        for (int i = 0; i < words.length; i++) {
            if ((words[i] & other.words[i]) != 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * Counts common members without creating an intersection or changing either set.
     * @throws IllegalArgumentException if the capacities differ
     */
    public int intersectionSize(BitSet other) {
        requireSameCapacity(other);
        if (other == this) {
            return size;
        }
        if (isEmpty() || other.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (int i = 0; i < words.length; i++) {
            count += Long.bitCount(words[i] & other.words[i]);
        }
        return count;
    }

    /**
     * Visits common members in ascending order without creating an intermediate set.
     * The action must not modify either input during traversal.
     * @throws IllegalArgumentException if the capacities differ
     * @throws NullPointerException if the action is null
     */
    public void forEachCommon(BitSet other, IntConsumer action) {
        requireSameCapacity(other);
        Objects.requireNonNull(action);
        if (isEmpty() || other.isEmpty()) {
            return;
        }
        for (int i = 0; i < words.length; i++) {
            for (long bits = words[i] & other.words[i]; bits != 0; bits &= bits - 1) {
                action.accept(i * Long.SIZE + Long.numberOfTrailingZeros(bits));
            }
        }
    }

    /**
     * Replaces this set with the intersection of {@code a} and {@code b}.
     * This set may also be either input. All three capacities must match.
     * @throws IllegalArgumentException if the capacities differ
     */
    public void intersectionInto(BitSet a, BitSet b) {
        requireSameCapacity(a);
        requireSameCapacity(b);
        if (a.isEmpty() || b.isEmpty()) {
            clear();
            return;
        }
        writeIntersection(a, b, words.length);
    }

    private void writeIntersection(BitSet a, BitSet b, int common) {
        int count = 0;
        for (int i = 0; i < common; i++) {
            long word = a.words[i] & b.words[i];
            words[i] = word;
            count += Long.bitCount(word);
        }
        size = count;
    }

    /** Keeps only members also present in the other set of equal capacity. */
    public void and(BitSet other) {
        requireSameCapacity(other);
        retainAll(other);
    }

    /** Adds all members from the other set of equal capacity. */
    public void or(BitSet other) {
        requireSameCapacity(other);
        addAll(other);
    }

    /** Removes members present in the other set of equal capacity. */
    public void andNot(BitSet other) {
        requireSameCapacity(other);
        removeAll(other);
    }

    /** Toggles the members of the other set of equal capacity. */
    public void xor(BitSet other) {
        requireSameCapacity(other);
        int count = 0;
        for (int i = 0; i < words.length; i++) {
            words[i] ^= other.words[i];
            count += Long.bitCount(words[i]);
        }
        size = count;
    }

    /** Returns a new intersection, leaving both inputs unchanged. */
    public static BitSet intersection(BitSet a, BitSet b) {
        if (a == b) {
            return a.clone();
        }
        a.requireSameCapacity(b);
        var result = new BitSet(a.capacity);
        result.writeIntersection(a, b, result.words.length);
        return result;
    }

    /** Returns a new union, leaving both inputs unchanged. */
    public static BitSet union(BitSet a, BitSet b) {
        var result = a.clone();
        result.or(b);
        return result;
    }

    /** Returns a new set of members in {@code a} but absent from {@code b}. */
    public static BitSet difference(BitSet a, BitSet b) {
        var result = a.clone();
        result.andNot(b);
        return result;
    }

    /** Returns a new set of members present in exactly one input. */
    public static BitSet symmetricDifference(BitSet a, BitSet b) {
        var result = a.clone();
        result.xor(b);
        return result;
    }

    /** Returns a new set of absent members in {@code [0, set.getCapacity())}. */
    public static BitSet not(BitSet set) {
        var result = set.clone();
        result.flip(0, set.capacity);
        return result;
    }

    @Override
    public boolean equals(Object object) {
        if (object == this) {
            return true;
        }
        if (!(object instanceof BitSet other)) {
            return super.equals(object);
        }
        // Equal counts and identical common words imply that any extra words are empty.
        int common = Math.min(words.length, other.words.length);
        return size == other.size && Arrays.equals(words, 0, common, other.words, 0, common);
    }

    @Override
    public int hashCode() {
        int hash = 0;
        for (int i = 0; i < words.length; i++) {
            for (long word = words[i]; word != 0; word &= word - 1) {
                hash += i * Long.SIZE + Long.numberOfTrailingZeros(word);
            }
        }
        return hash;
    }

    @Override
    public String toString() {
        if (isEmpty()) {
            return "{}";
        }
        var result = new StringBuilder("{");
        var it = intIterator();
        result.append(it.nextInt());
        while (it.hasNext()) {
            result.append(", ").append(it.nextInt());
        }
        return result.append('}').toString();
    }

    @Override
    public Iterator<Integer> iterator() {
        return intIterator();
    }

    /** Iterates in ascending order without boxing when using {@link PrimitiveIterator.OfInt#nextInt()}. */
    public PrimitiveIterator.OfInt intIterator() {
        return new BitSetIterator();
    }

    @Override
    public Spliterator<Integer> spliterator() {
        return new BitSetSpliterator();
    }

    // A count bounds each traversal, including prefixes that end in the middle of a word.
    private abstract class BitCursor {
        int remaining = -1;
        int word;
        long pending;

        final void bind() {
            if (remaining < 0) {
                remaining = size;
                pending = remaining == 0 ? 0 : words[0];
            }
        }

        final void advanceWord() {
            if (++word >= words.length) {
                throw new ConcurrentModificationException();
            }
            pending = words[word];
        }

        final int takeNext() {
            while (pending == 0) {
                advanceWord();
            }
            int next = word * Long.SIZE + Long.numberOfTrailingZeros(pending);
            pending &= pending - 1;
            remaining--;
            return next;
        }
    }

    private final class BitSetIterator extends BitCursor implements PrimitiveIterator.OfInt {
        private int lastReturned = -1;

        BitSetIterator() {
            bind();
        }

        @Override
        public boolean hasNext() {
            return remaining > 0;
        }

        @Override
        public int nextInt() {
            if (!hasNext()) {
                throw new NoSuchElementException();
            }
            lastReturned = takeNext();
            return lastReturned;
        }

        @Override
        public void remove() {
            if (lastReturned < 0) {
                throw new IllegalStateException();
            }
            BitSet.this.remove(lastReturned);
            lastReturned = -1;
        }
    }

    private final class BitSetSpliterator extends BitCursor implements Spliterator.OfInt {
        @Override
        public boolean tryAdvance(IntConsumer action) {
            Objects.requireNonNull(action);
            bind();
            if (remaining == 0) {
                return false;
            }
            action.accept(takeNext());
            return true;
        }

        @Override
        public void forEachRemaining(IntConsumer action) {
            Objects.requireNonNull(action);
            bind();
            while (remaining > 0) {
                action.accept(takeNext());
            }
        }

        @Override
        public OfInt trySplit() {
            bind();
            if (remaining < 2) {
                return null;
            }
            var prefix = new BitSetSpliterator();
            prefix.word = word;
            prefix.pending = pending;
            prefix.remaining = remaining / 2;
            remaining -= prefix.remaining;

            // Skip the prefix by whole words, then drop any remaining low bits.
            int skip = prefix.remaining;
            while (skip > 0) {
                int count = Long.bitCount(pending);
                if (count > skip) {
                    for (int i = 0; i < skip; i++) {
                        pending &= pending - 1;
                    }
                    break;
                }
                skip -= count;
                advanceWord();
            }
            return prefix;
        }

        @Override
        public long estimateSize() {
            bind();
            return remaining;
        }

        @Override
        public int characteristics() {
            return ORDERED | DISTINCT | SORTED | NONNULL | SIZED | SUBSIZED;
        }

        @Override
        public Comparator<? super Integer> getComparator() {
            return null;
        }
    }
}
