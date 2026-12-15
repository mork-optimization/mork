package es.urjc.etsii.grafo.util.collections;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.*;
import java.util.stream.StreamSupport;

import static es.urjc.etsii.grafo.util.collections.BitSet.*;
import static java.lang.Integer.valueOf;
import static org.junit.jupiter.api.Assertions.*;

public class BitSetTest {

    @ParameterizedTest
    @ValueSource(ints = {-1, -5, Integer.MIN_VALUE})
    void negativeCapacity(int size){
        assertThrows(NegativeArraySizeException.class, () -> new BitSet(size));
        assertThrows(NegativeArraySizeException.class, () -> new BitSet(size, List.of()));
        assertThrows(NegativeArraySizeException.class, () -> new BitSet(size, new BitSet(0)));
    }

    @Test
    void testAddGet(){
        BitSet set = new BitSet(100);
        assertFalse(set.get(1));
        assertTrue(set.add(1));
        assertTrue(set.get(1));
        assertFalse(set.add(1));

        assertTrue(set.add(2));
        assertFalse(set.add(2));

        assertFalse(set.add(1));

        assertTrue(set.add(10));
        assertTrue(set.add(12));
        assertTrue(set.add(14));
        assertFalse(set.add(10));
        assertFalse(set.add(12));
        assertFalse(set.add(14));

        assertFalse(set.add(2));
        set.add(2, 2);
        assertEquals(Set.of(1, 2, 10, 12, 14), set);

        assertThrows(IndexOutOfBoundsException.class, () -> set.get(-1));
        assertThrows(IndexOutOfBoundsException.class, () -> set.get(100*2));
    }

    @Test
    void addTestJDK(){
        BitSet set = new BitSet(100);
        assertTrue(set.add(valueOf(1)));
        assertFalse(set.add(valueOf(1)));

        assertTrue(set.add(valueOf(2)));
        assertFalse(set.add(valueOf(2)));

        assertFalse(set.add(valueOf(1)));

        assertTrue(set.add(valueOf(10)));
        assertTrue(set.add(valueOf(12)));
        assertTrue(set.add(valueOf(14)));
        assertFalse(set.add(valueOf(10)));
        assertFalse(set.add(valueOf(12)));
        assertFalse(set.add(valueOf(14)));

        assertFalse(set.add(valueOf(2)));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 5, 20})
    void contains(int n){
        BitSet set = new BitSet(100);
        assertFalse(set.contains(n));
        set.add(n);
        assertTrue(set.contains(n));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 5, 20})
    void containsJDK(Integer n){
        BitSet set = new BitSet(100);
        assertFalse(set.contains(n));
        set.add(n);
        assertTrue(set.contains(n));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 5, 20})
    void testRemove(int n){
        BitSet set = new BitSet(100);
        assertFalse(set.remove(n));
        set.add(n);
        assertTrue(set.remove(n));

        assertThrows(IndexOutOfBoundsException.class, () -> set.remove(-1));
        assertThrows(IndexOutOfBoundsException.class, () -> set.remove(100*2));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 5, 20})
    void testRemoveWithRange(int n){
        BitSet set = new BitSet(100);
        assertFalse(set.remove(n));
        set.add(n);
        set.remove(n, n);
        assertTrue(set.contains(n));
        set.remove(n, n+1);
        assertFalse(set.contains(n));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 5, 20})
    void testRemoveJDK(Integer n){
        Set<Integer> set = new BitSet(100);
        assertFalse(set.remove(n));
        set.add(n);
        assertTrue(set.remove(n));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 5, 20})
    void removeMultiple(int n){
        var list = Arrays.asList(1,2,3,4,6,7,8,9,10);
        BitSet set = new BitSet(100);
        set.addAll(list);
        assertFalse(set.remove(n));
        set.add(n);
        assertTrue(set.remove(n));
    }

    @Test
    void testSize(){
        BitSet set = new BitSet(100);
        var list = Arrays.asList(1, 2, 3, 7, 20);
        assertTrue(set.isEmpty());
        assertEquals(0, set.size());
        set.addAll(list);
        assertEquals(list.size(), set.size());
        assertFalse(set.isEmpty());
    }

    @Test
    void testIterator(){
        BitSet set = new BitSet(100);
        var list = Arrays.asList(1,2,3,4,6,7,8,9,10);
        set.addAll(list);
        var visited = new ArrayList<Integer>();
        for (int integer : set) {
            visited.add(integer);
        }
        assertEquals(list, visited);
        visited.clear();
        set.iterator().forEachRemaining(visited::add);
        assertEquals(list, visited);
    }

    @Test
    void testIteratorRemove(){
        BitSet set = new BitSet(100);
        set.addAll(Arrays.asList(1,2,3,4,6,7,8,9,10,99));
        for (var iterator = set.iterator(); iterator.hasNext(); ) {
            int integer = iterator.next();
            if(integer == 4 || integer == 1 || integer == 99){
                iterator.remove();
            }
        }

        var correct = new BitSet(100);
        correct.addAll(Arrays.asList(2,3,6,7,8,9,10));
        assertEquals(correct, set);
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, -50, Integer.MIN_VALUE, Integer.MAX_VALUE, 1000, 64})
    void addOutOfRange(int n){
        BitSet set = new BitSet(10);
        Assertions.assertThrows(IndexOutOfBoundsException.class, () -> set.add(n));
    }

    @Test
    void iteratorRemovalRequiresOneSuccessfulNext() {
        var set = of(65, 0, 64);
        var it = set.intIterator();
        assertThrows(IllegalStateException.class, it::remove);
        assertEquals(0, it.nextInt());
        it.remove();
        assertThrows(IllegalStateException.class, it::remove);
        assertTrue(it.hasNext());
        assertEquals(64, it.next());
        assertFalse(it.hasNext());
        it.remove();
        assertTrue(set.isEmpty());
        assertThrows(IllegalStateException.class, it::remove);
        assertThrows(NoSuchElementException.class, it::next);
        assertThrows(NoSuchElementException.class, it::nextInt);
    }

    @Test
    void testToString(){
        var set = new BitSet(1_000_000);
        assertEquals("{}", set.toString());
        set.add(1);
        assertEquals("{1}", set.toString());
        for (int i = 0; i < 128*64+1; i++) {
            set.add(i);
        }
        var str = set.toString();
        assertEquals(128*64+1, set.size());
        assertEquals(set.size(), str.split(",").length);
    }

    @Test
    void addRemoveRanges(){
        int size = 1024;
        var set = new BitSet(size);
        for (int i = 0; i < size; i++) {
            assertEquals(-1, set.nextSetBit(i));
            assertEquals(-1, set.previousSetBit(i));

            assertEquals(i, set.nextClearBit(i));
            assertEquals(i, set.previousClearBit(i));
        }

        set.add(1, 10);
        assertEquals(9, set.size());
        assertFalse(set.contains(0));
        for (int i = 1; i < 10; i++) {
            assertTrue(set.contains(i));
        }
        for (int i = 10; i < 100; i++) {
            assertFalse(set.contains(i));
        }
        set.remove(5, 7);
        assertEquals(7, set.size());

        assertFalse(set.contains(0));
        assertTrue(set.contains(1));
        assertTrue(set.contains(2));
        assertTrue(set.contains(3));
        assertTrue(set.contains(4));
        assertFalse(set.contains(5));
        assertFalse(set.contains(6));
        assertTrue(set.contains(7));
        assertTrue(set.contains(8));
        assertTrue(set.contains(9));

        for (int i = 10; i < size; i++) {
            assertFalse(set.contains(i));
        }

        set.add(0, size);
        for (int i = 0; i < size; i++) {
            assertEquals(i, set.nextSetBit(i));
            assertEquals(i, set.previousSetBit(i));

            assertEquals(-1, set.nextClearBit(i));
            assertEquals(-1, set.previousClearBit(i));
        }
        assertEquals(size, set.size());
        set.remove(0, size);
        for (int i = 0; i < size; i++) {
            assertEquals(-1, set.nextSetBit(i));
            assertEquals(-1, set.previousSetBit(i));

            assertEquals(i, set.nextClearBit(i));
            assertEquals(i, set.previousClearBit(i));
        }
        assertEquals(0, set.size());

        assertThrows(IndexOutOfBoundsException.class, () -> set.add(-1, 1));
        assertThrows(IndexOutOfBoundsException.class, () -> set.add(1, size *2));
        assertThrows(IndexOutOfBoundsException.class, () -> set.add(size*2, size*4));
        assertThrows(IndexOutOfBoundsException.class, () -> set.add(6, 5));

        assertThrows(IndexOutOfBoundsException.class, () -> set.remove(-1, 1));
        assertThrows(IndexOutOfBoundsException.class, () -> set.remove(1, size *2));
        assertThrows(IndexOutOfBoundsException.class, () -> set.remove(size*2, size*4));
        assertThrows(IndexOutOfBoundsException.class, () -> set.remove(6, 5));
    }

    @Test
    void bulkChangesAreReportedEvenWhenWordHashesCollide() {
        // The bits at 0 and 32 cancel when Arrays.hashCode folds a long into an int.
        var a = of(64, 0, 32);
        var b = a.clone();
        assertTrue(a.removeAll(b));
        assertTrue(a.isEmpty());
        assertFalse(a.removeAll(b));
        assertTrue(b.retainAll(of(64, 1)));
        assertTrue(b.isEmpty());
        assertFalse(b.retainAll(a));
    }

    @Test
    void equalityFollowsSetContractAcrossImplementations() {
        var elements = List.of(0, 1, 63, 64);
        var bitSet = new BitSet(65, elements);
        var differentCapacity = new BitSet(257, elements);
        Set<Integer> hashSet = new HashSet<>(elements);
        Set<Integer> immutableSet = Set.copyOf(elements);
        Set<Integer> firstView = Collections.unmodifiableSet(bitSet);
        Set<Integer> secondView = Collections.unmodifiableSet(bitSet);
        Set<Integer> differentBackingView = Collections.unmodifiableSet(differentCapacity);
        var equalSets = List.of(
                bitSet,
                differentCapacity,
                hashSet,
                immutableSet,
                firstView,
                secondView,
                differentBackingView
        );

        for (var left : equalSets) {
            for (var right : equalSets) {
                assertEquals(left, right);
                assertEquals(left.hashCode(), right.hashCode());
            }
        }

        var uniqueSets = new HashSet<Set<Integer>>();
        uniqueSets.addAll(equalSets);
        assertEquals(1, uniqueSets.size());
    }

    @Test
    void equalityAndContainsAllHandleDifferentCapacities() {
        var small = BitSet.of(64, 1);
        var largeWithDifferentElement = BitSet.of(128, 65);
        var largeSuperset = BitSet.of(128, 1, 65);

        assertNotEquals(small, largeWithDifferentElement);
        assertNotEquals(largeWithDifferentElement, small);
        assertFalse(small.containsAll(largeWithDifferentElement));
        assertFalse(largeWithDifferentElement.containsAll(small));
        assertFalse(small.containsAll(largeSuperset));
        assertTrue(largeSuperset.containsAll(small));
        assertNotEquals(small, largeSuperset);
        assertNotEquals(largeSuperset, small);
        assertTrue(small.containsAll(of(257, 1)));
        assertFalse(of(64, 1, 2).containsAll(largeSuperset));
    }

    @Test
    void containsReturnsFalseForUnsupportedOrOutOfCapacityValues() {
        var set = BitSet.of(10, 1, 3, 5);

        assertFalse(set.contains(null));
        assertFalse(set.contains("1"));
        assertFalse(set.contains(-1));
        assertFalse(set.contains(10));
        assertFalse(set.containsAll(Set.of(10)));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 63, 64, 65, 127, 128, 129})
    void emptySetSupportsAllTraversals(int capacity) {
        var empty = new BitSet(capacity);
        Set<Integer> standardEmpty = Set.of();
        Set<Integer> view = Collections.unmodifiableSet(empty);

        assertEquals(empty, standardEmpty);
        assertEquals(standardEmpty, empty);
        assertEquals(empty, view);
        assertEquals(view, empty);
        assertEquals(0, empty.hashCode());
        assertFalse(empty.iterator().hasNext());
        assertThrows(NoSuchElementException.class, () -> empty.iterator().next());
        assertThrows(IllegalStateException.class, () -> empty.iterator().remove());
        assertArrayEquals(new Object[0], view.toArray());
        assertEquals("{}", empty.toString());
        assertEquals(0, empty.stream().count());
        assertEquals(List.of(), view.stream().toList());
        assertTrue(view.parallelStream().findFirst().isEmpty());
        assertEquals(List.of(), empty.stream().toList());
        assertEquals(List.of(), empty.parallelStream().toList());

        var spliterator = empty.spliterator();
        assertEquals(0, spliterator.estimateSize());
        assertNull(spliterator.trySplit());
        assertFalse(spliterator.tryAdvance(bit -> fail("Unexpected bit " + bit)));
        spliterator.forEachRemaining(bit -> fail("Unexpected bit " + bit));
    }

    @Test
    void testNot(){
        var set1 = BitSet.of(100, 1, 7, 9);
        var set2 = BitSet.not(set1);
        assertEquals(3, set1.size());
        assertEquals(100 - set1.size(), set2.size());
        for (int i = 0; i < set1.getCapacity(); i++) {
            assertNotEquals(set1.contains(i), set2.contains(i));
        }
    }

    @Test
    void copiesRespectCapacityAndOwnTheirStorage() {
        var original = of(65, 1, 63);
        var view = Collections.unmodifiableSet(original);
        for (var copy : List.of(original.clone(), new BitSet(original), new BitSet(65, original))) {
            assertEquals(original, copy);
            assertEquals(65, copy.getCapacity());
            copy.xor(original);
            assertTrue(copy.isEmpty());
            assertEquals(Set.of(1, 63), original);
        }
        for (var source : List.of(original, view)) {
            var larger = new BitSet(129, source);
            assertEquals(129, larger.getCapacity());
            assertTrue(larger.add(128));
            assertEquals(Set.of(1, 63, 128), larger);
            var smaller = new BitSet(64, source);
            assertEquals(64, smaller.getCapacity());
            assertEquals(original, smaller);
            assertThrows(IndexOutOfBoundsException.class, () -> new BitSet(63, source));
        }
        original.clear();
        assertTrue(view.isEmpty());
        original.add(64);
        assertEquals(Set.of(64), view);
        assertEquals(view, original);
        assertEquals(original, view);
        assertThrows(UnsupportedOperationException.class, () -> view.remove(64));
    }

    @Test
    void flip(){
        int size = 1000;
        var set = new BitSet(size);
        assertFalse(set.contains(0));
        assertEquals(0, set.size());

        set.flip(0);
        assertTrue(set.contains(0));
        assertEquals(1, set.size());

        set.flip(0);
        assertFalse(set.contains(0));
        assertEquals(0, set.size());

        set.flip(0, size);
        assertEquals(size, set.size());
        set.flip(0, size);
        assertEquals(0, set.size());

        set.flip(0, 0); // Does nothing
        assertEquals(0, set.size());
        set.flip(0, 1); // One bit flip
        assertTrue(set.contains(0));

        assertThrows(IndexOutOfBoundsException.class, () -> set.flip(-1, 5));
        assertThrows(IndexOutOfBoundsException.class, () -> set.flip(5, size*2));
        assertThrows(IndexOutOfBoundsException.class, () -> set.flip(5, -1));
        assertThrows(IndexOutOfBoundsException.class, () -> set.flip(-1));
    }

    @Test
    void copyFromCollectionAndStream(){
        var list = Arrays.asList(1, 3, 5, 7, 9);
        var set = new BitSet(100, list);
        assertEquals(set.size(), list.size());
        for (int i = 0; i < 100; i++) {
            assertEquals(list.contains(i), set.contains(i));
        }
        var actual = new ArrayList<Integer>();
        set.forEach(actual::add);
        assertEquals(list, actual);
        assertEquals(list, set.stream().parallel().toList());
    }

    @Test
    void testCapacity(){
        assertThrows(NegativeArraySizeException.class, () -> new BitSet(-1));
        assertEquals(0, new BitSet(0).getCapacity());
        assertEquals(1, new BitSet(1).getCapacity());
        assertEquals(2, new BitSet(2).getCapacity());
        assertEquals(64, new BitSet(64).getCapacity());
        assertEquals(63, new BitSet(63).getCapacity());
        assertEquals(47, new BitSet(47).getCapacity());
        assertEquals(65, new BitSet(65).getCapacity());
        assertEquals(127, new BitSet(127).getCapacity());
        assertEquals(128, new BitSet(128).getCapacity());
        assertEquals(129, new BitSet(129).getCapacity());
    }

    @Test
    void retainAllRemoveAll(){
        int size = 1024;
        BitSet set = new BitSet(size);
        set.addAll(Arrays.asList(1, 3, 5, 7, 9, 11, 13, 15, 17));
        assertTrue(set.retainAll(Arrays.asList(1,2,3,4,5,6,7,8,9)));
        assertEquals(of(size, 1,3,5,7,9), set);
        assertTrue(set.retainAll(of(1024, 1,2,3,4,6,7,8,9)));
        assertEquals(of(size, 1,3,7,9), set);

        assertTrue(set.removeAll(Arrays.asList(1, 5)));
        assertEquals(of(size, 3,7,9), set);
        assertFalse(set.removeAll(Arrays.asList(1, 5)));

        assertTrue(set.removeAll(of(1024, 3,9)));
        assertEquals(of(size, 7), set);
    }

    @Test
    void testIntersects(){
        int size = 1024;
        BitSet set = new BitSet(size);
        set.add(1);
        BitSet set2 = new BitSet(size);
        assertFalse(set.intersects(set2));
        set2.add(2);
        assertFalse(set.intersects(set2));
        set.add(2);
        assertTrue(set.intersects(set2));
        set2.add(1);
        assertTrue(set.intersects(set2));
        set2.remove(2);
        assertTrue(set.intersects(set2));
    }

    @Test
    void intersectionSizeCountsAcrossWordBoundariesWithoutChangingInputs() {
        var a = of(129, 0, 1, 63, 64, 127, 128);
        var b = of(129, 1, 63, 64, 65, 128);
        assertEquals(4, a.intersectionSize(b));
        assertEquals(4, b.intersectionSize(a));
        assertEquals(0, a.intersectionSize(of(129, 2, 65)));
        assertEquals(Set.of(0, 1, 63, 64, 127, 128), a);
        assertEquals(Set.of(1, 63, 64, 65, 128), b);
    }

    @Test
    void forEachCommonVisitsOnlySharedMembersInAscendingOrder() {
        var a = of(257, 0, 1, 63, 64, 127, 256);
        var b = of(257, 1, 63, 64, 65, 256);
        var visited = new ArrayList<Integer>();
        a.forEachCommon(b, visited::add);
        assertEquals(List.of(1, 63, 64, 256), visited);
        a.forEachCommon(of(257, 2, 65), i -> fail("Unexpected member " + i));
        assertEquals(Set.of(0, 1, 63, 64, 127, 256), a);
        assertEquals(Set.of(1, 63, 64, 65, 256), b);
    }

    @Test
    void intersectionIntoOverwritesTheDestinationAndAllowsEitherInputAsDestination() {
        var a = of(129, 0, 1, 63, 64, 128);
        var b = of(129, 1, 63, 65, 128);
        var expected = Set.of(1, 63, 128);
        var result = of(129, 2, 3, 64, 127);
        result.intersectionInto(a, b);
        assertEquals(expected, result);
        assertEquals(Set.of(0, 1, 63, 64, 128), a);
        assertEquals(Set.of(1, 63, 65, 128), b);
        result.intersectionInto(a, of(129, 2));
        assertTrue(result.isEmpty());

        var left = a.clone();
        left.intersectionInto(left, b);
        assertEquals(expected, left);
        b.intersectionInto(a, b);
        assertEquals(expected, b);
        b.intersectionInto(b, b);
        assertEquals(expected, b);
    }

    @Test
    void intersectionOperationsValidateInputsBeforeWritingOrVisiting() {
        var a = of(65, 64);
        var b = of(66, 64);
        var result = of(65, 1, 2);
        assertThrows(IllegalArgumentException.class, () -> result.intersectionInto(a, b));
        assertThrows(IllegalArgumentException.class, () -> result.intersectionInto(b, a));
        assertThrows(IllegalArgumentException.class, () -> result.intersectionInto(b, b));
        assertEquals(Set.of(1, 2), result);
        assertThrows(IllegalArgumentException.class, () -> a.forEachCommon(b, i -> fail()));
        var empty = new BitSet(0);
        assertThrows(NullPointerException.class, () -> empty.forEachCommon(empty, null));
    }

    @Test
    void testContainsAll(){
        int size = 1024;
        BitSet set = new BitSet(size);
        BitSet set2 = new BitSet(size);
        var set3 = new HashSet<Integer>();

        assertTrue(set.containsAll(set2));
        assertTrue(set.containsAll(set3));
        assertTrue(set2.containsAll(set));
        assertTrue(set2.containsAll(set3));
        set.add(1);
        assertTrue(set.containsAll(set2));
        assertFalse(set2.containsAll(set));
        set2.add(2);
        assertFalse(set.containsAll(set2));
        assertFalse(set2.containsAll(set));
        set.add(2);
        assertTrue(set.containsAll(set2));
        assertFalse(set2.containsAll(set));
        set2.add(1);
        assertTrue(set.containsAll(set2));
        assertTrue(set2.containsAll(set));
        set2.remove(2);
        assertTrue(set.containsAll(set2));
        assertFalse(set2.containsAll(set));
    }

    @Test
    void invalidSizes(){
        var set = new BitSet(1024);
        assertThrows(IndexOutOfBoundsException.class, () -> set.add(-1));
        assertThrows(IndexOutOfBoundsException.class, () -> set.add(1024));
        assertThrows(IndexOutOfBoundsException.class, () -> set.add(5, 4));
    }

    @Test
    void testUnion(){
        int size = 1024;
        assertEquals(union(of(size, 0), of(size, 4, 5)), of(size, 0, 4, 5));
        assertEquals(union(of(size), of(size, 4, 5)), of(size, 4, 5));
        assertEquals(union(of(size), of(size)), of(size));
        assertEquals(union(of(size, 1, 2, 3), of(size, 2, 3)), of(size, 1, 2, 3));
        assertEquals(union(of(size, 2, 3), of(size, 1, 2, 3)), of(size, 1, 2, 3));
        assertEquals(union(of(size, 1, 2, 3, 5), of(size, 1, 2, 3, 4)), of(size, 1, 2, 3, 4, 5));

        assertThrows(IllegalArgumentException.class, () -> union(of(size), of(size * 2)));
    }

    @Test
    void testIntersection(){
        int size = 1024;
        assertEquals(intersection(of(size, 0), of(size, 4, 5)), of(size));
        assertEquals(intersection(of(size), of(size, 4, 5)), of(size));
        assertEquals(intersection(of(size), of(size)), of(size));
        assertEquals(intersection(of(size, 1, 2, 3), of(size, 2, 3)), of(size, 2, 3));
        assertEquals(intersection(of(size, 2, 3), of(size, 1, 2, 3)), of(size, 2, 3));
        assertEquals(intersection(of(size, 1, 2, 3, 5), of(size, 1, 2, 3, 4)), of(size, 1, 2, 3));

        assertThrows(IllegalArgumentException.class, () -> intersection(of(size), of(size * 2)));

    }

    @Test
    void testDifference(){
        int size = 1024;
        assertEquals(difference(of(size, 0), of(size, 4, 5)), of(size, 0));
        assertEquals(difference(of(size), of(size, 4, 5)), of(size));
        assertEquals(difference(of(size), of(size)), of(size));
        assertEquals(difference(of(size, 1, 2, 3), of(size, 2, 3)), of(size, 1));
        assertEquals(difference(of(size, 2, 3), of(size, 1, 2, 3)), of(size));
        assertEquals(difference(of(size, 1, 2, 3, 5), of(size, 1, 2, 3, 4)), of(size, 5));

        assertThrows(IllegalArgumentException.class, () -> difference(of(size), of(size * 2)));

    }

    @Test
    void testSymmetricDifference(){
        int size = 1024;
        assertEquals(symmetricDifference(of(size, 0), of(size, 4, 5)), of(size, 0, 4, 5));
        assertEquals(symmetricDifference(of(size), of(size, 4, 5)), of(size, 4, 5));
        assertEquals(symmetricDifference(of(size), of(size)), of(size));
        assertEquals(symmetricDifference(of(size, 1, 2, 3), of(size, 2, 3)), of(size, 1));
        assertEquals(symmetricDifference(of(size, 2, 3), of(size, 1, 2, 3)), of(size, 1));
        assertEquals(symmetricDifference(of(size, 1, 2, 3, 5), of(size, 1, 2, 3, 4)), of(size, 4, 5));

        assertThrows(IllegalArgumentException.class, () -> symmetricDifference(of(size), of(size * 2)));
    }

    @Test
    void testEquals(){
        var set = of(10, 1, 3, 5);
        assertNotEquals(set, this);
        assertEquals(set, of(1024, 1, 3, 5));
        assertEquals(set, of(10, 1, 3, 5));
        assertEquals(set, set);
        assertNotEquals(set, of(10, 1, 5));
    }


    @Test
    void splittingAfterPartialTraversalPreservesOrderAndExactSizes() {
        var set = of(513, 0, 1, 31, 32, 63, 64, 65, 127, 128, 129, 511);
        var stream = set.stream();
        var suffix = set.spliterator();
        set.add(512); // Both traversals bind after this change.
        var expected = List.of(0, 1, 31, 32, 63, 64, 65, 127, 128, 129, 511, 512);
        assertEquals(expected, stream.toList());
        assertEquals(expected, set.parallelStream().toList());
        assertEquals(expected, Collections.unmodifiableSet(set).stream().parallel().toList());
        assertTrue(suffix.hasCharacteristics(Spliterator.ORDERED | Spliterator.SORTED | Spliterator.DISTINCT
                | Spliterator.NONNULL | Spliterator.SIZED | Spliterator.SUBSIZED));
        assertNull(suffix.getComparator());
        assertEquals(expected.size(), suffix.getExactSizeIfKnown());
        var actual = new ArrayList<Integer>();
        assertTrue(suffix.tryAdvance(actual::add));
        assertEquals(expected.size() - 1, suffix.getExactSizeIfKnown());
        var prefix = suffix.trySplit();
        assertNotNull(prefix);
        assertEquals(expected.size() - 1, prefix.getExactSizeIfKnown() + suffix.getExactSizeIfKnown());
        prefix.forEachRemaining(actual::add);
        assertEquals(0, prefix.getExactSizeIfKnown());
        actual.addAll(StreamSupport.stream(suffix, false).toList());
        assertEquals(expected, actual);
        assertEquals(0, suffix.getExactSizeIfKnown());
        assertFalse(suffix.tryAdvance(actual::add));
        assertNull(suffix.trySplit());
    }

    @Test
    void streamOfUnsplitRemainderUsesRemainingSize() {
        var sp = of(3, 0, 1, 2).spliterator();
        assertTrue(sp.tryAdvance(i -> assertEquals(0, i)));
        assertEquals(List.of(1, 2), StreamSupport.stream(sp, false).toList());
        assertEquals(0, sp.estimateSize());
    }

    @Test
    void testNextPreviousBitExceptions(){
        int size = 1024;
        var set = of(size, 1, 2, 4, 6, 8);

        assertThrows(IndexOutOfBoundsException.class, () -> set.previousSetBit(-2));
        assertEquals(-1, set.previousSetBit(-1));
        assertThrows(IndexOutOfBoundsException.class, () -> set.previousSetBit(size*2));
        assertThrows(IndexOutOfBoundsException.class, () -> set.previousClearBit(-2));
        assertEquals(-1, set.previousClearBit(-1));
        assertThrows(IndexOutOfBoundsException.class, () -> set.previousClearBit(size*2));

        assertThrows(IndexOutOfBoundsException.class, () -> set.nextSetBit(-1));
        assertThrows(IndexOutOfBoundsException.class, () -> set.nextSetBit(-2));
        assertThrows(IndexOutOfBoundsException.class, () -> set.nextSetBit(size*2));

        assertThrows(IndexOutOfBoundsException.class, () -> set.nextClearBit(-1));
        assertThrows(IndexOutOfBoundsException.class, () -> set.nextClearBit(-2));
        assertThrows(IndexOutOfBoundsException.class, () -> set.nextClearBit(size*2));
    }

    @Test
    void validateCapacityBehavior(){
        var set1 = new BitSet(6);
        assertThrows(IndexOutOfBoundsException.class, () -> set1.add(7));
        assertThrows(IndexOutOfBoundsException.class, () -> set1.remove(7));
        assertThrows(IndexOutOfBoundsException.class, () -> set1.get(7));
    }

    @Test
    void testXor(){
        var set1 = BitSet.of(10, 1, 5, 8);
        var set2 = BitSet.of(10, 2, 4, 5);
        var expectedSet3 = BitSet.of(10, 1, 2, 4, 8);
        set1.xor(set2);

        assertEquals(expectedSet3, set1);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 63, 64, 65, 127, 128, 129})
    void rangesAndScansRespectTheExactCapacity(int capacity) {
        var set = new BitSet(capacity);
        assertEquals(-1, set.nextSetBit(0));
        assertEquals(-1, set.nextSetBit(capacity));
        assertEquals(-1, set.nextClearBit(capacity));
        assertEquals(-1, set.previousSetBit(-1));
        assertEquals(-1, set.previousClearBit(-1));
        set.add(0, capacity);
        set.add(capacity, capacity);
        set.remove(capacity, capacity);
        set.flip(capacity, capacity);
        assertEquals(capacity, set.size());
        assertEquals(-1, set.nextClearBit(0));
        assertEquals(-1, set.previousClearBit(capacity - 1));
        int forward = 0;
        for (int i = set.nextSetBit(0); i >= 0; i = set.nextSetBit(i + 1)) {
            assertEquals(forward++, i);
        }
        assertEquals(capacity, forward);
        int backward = capacity;
        for (int i = set.previousSetBit(capacity - 1); i >= 0; i = set.previousSetBit(i - 1)) {
            assertEquals(--backward, i);
        }
        assertEquals(0, backward);
        if (capacity > 0) {
            set.remove(0);
            assertEquals(0, set.nextClearBit(0));
            assertEquals(-1, set.nextClearBit(1));
        }
        assertThrows(IndexOutOfBoundsException.class, () -> set.flip(capacity + 1, capacity + 1));
        assertThrows(IndexOutOfBoundsException.class, () -> set.nextSetBit(capacity + 1));
        assertThrows(IndexOutOfBoundsException.class, () -> set.previousClearBit(capacity));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 63, 64, 65, 127, 128, 129})
    void algebraSupportsEmptyAndIdenticalOperands(int capacity) {
        var empty = new BitSet(capacity);
        var full = BitSet.not(empty);
        assertEquals(capacity, full.size());
        assertTrue(empty.isEmpty());
        assertEquals(empty, BitSet.not(full));
        assertFalse(empty.removeAll(empty));
        assertFalse(empty.retainAll(empty));
        assertTrue(full.containsAll(full));
        assertFalse(full.addAll(full));
        assertFalse(full.retainAll(full));
        var copy = full.clone();
        assertEquals(capacity > 0, copy.removeAll(copy));
        assertTrue(copy.isEmpty());
        assertEquals(empty, difference(full, full));
        assertEquals(empty, symmetricDifference(full, full));
        assertEquals(full, intersection(full, full));
        assertEquals(capacity, full.intersectionSize(full));
        assertEquals(capacity, full.intersectionSize(full.clone()));
        assertEquals(0, empty.intersectionSize(full));
        assertEquals(0, full.intersectionSize(empty));
        var visited = new ArrayList<Integer>();
        empty.forEachCommon(full, visited::add);
        full.forEachCommon(empty, visited::add);
        assertTrue(visited.isEmpty());
        full.forEachCommon(full, visited::add);
        assertEquals(new ArrayList<>(full), visited);
        copy.intersectionInto(full, full);
        assertEquals(full, copy);
        copy.intersectionInto(copy, empty);
        assertTrue(copy.isEmpty());
        assertEquals(full, union(full, empty));
        assertEquals(capacity, full.size());
        assertTrue(empty.isEmpty());
        full.and(full);
        full.or(full);
        assertEquals(capacity, full.size());
        full.xor(full);
        assertTrue(full.isEmpty());
        full.flip(0, capacity);
        full.andNot(full);
        assertTrue(full.isEmpty());
    }

    @Test
    void missingRemainingWordSignalsConcurrentModification() {
        var set = of(65, 0, 64);
        var it = set.iterator();
        assertEquals(0, it.next());
        set.remove(64);
        assertThrows(ConcurrentModificationException.class, it::next);
    }

    @Test
    void collectionMethodsTreatAbsentMembersConsistently() {
        Set<Integer> set = of(4, 0, 1, 2);
        assertFalse(set.remove(null));
        assertFalse(set.remove("1"));
        assertFalse(set.remove(-1));
        assertFalse(set.remove(4));
        assertTrue(set.removeAll(List.of(0, 4)));
        assertFalse(set.removeAll(List.of(4)));
        assertFalse(set.removeAll(List.of(4, 4)));
        assertEquals(Set.of(1, 2), set);
        assertThrows(IllegalArgumentException.class, () -> set.add(4));
        assertThrows(IllegalArgumentException.class, () -> set.addAll(List.of(-1)));
        assertThrows(IllegalArgumentException.class, () -> set.addAll(of(5, 4)));
        assertThrows(NullPointerException.class, () -> set.add(null));
    }

    @Test
    void bulkCardinalityHandlesUnmatchedWordsAndRepeatedUpdates() {
        var set = of(193, 1, 63, 66, 150, 192);
        var mask = of(65, 1, 2, 64);
        assertTrue(set.addAll(mask));
        assertFalse(set.addAll(mask));
        assertEquals(Set.of(1, 2, 63, 64, 66, 150, 192), set);
        assertTrue(set.removeAll(mask));
        assertFalse(set.removeAll(mask));
        assertEquals(Set.of(63, 66, 150, 192), set);
        assertTrue(set.retainAll(of(65, 63)));
        assertEquals(Set.of(63), set);
    }

    @Test
    void collectionOperationsWorkAcrossCapacitiesAndWrappers() {
        var mask = of(3, 1);
        for (var other : List.of(mask, Collections.unmodifiableSet(mask), Set.of(1))) {
            var a = of(65, 1, 64);
            assertTrue(a.removeAll(other));
            assertEquals(Set.of(64), a);
            assertFalse(a.removeAll(other));
            assertTrue(a.addAll(other));
            assertFalse(a.addAll(other));
            assertTrue(a.retainAll(other));
            assertEquals(Set.of(1), a);
            assertFalse(a.retainAll(other));
        }
        var wide = of(129, 1, 3, 128);
        for (var other : List.of(wide, Collections.unmodifiableSet(wide))) {
            var a = of(3, 0, 1);
            assertTrue(a.retainAll(other));
            assertEquals(Set.of(1), a);
            assertTrue(a.removeAll(other));
            assertTrue(a.isEmpty());
            assertThrows(IllegalArgumentException.class, () -> a.addAll(other));
        }
        var small = new BitSet(2);
        assertTrue(small.addAll(of(129, 1)));
        assertEquals(Set.of(1), small);
        assertThrows(IllegalArgumentException.class, () -> small.intersects(mask));
        assertThrows(IllegalArgumentException.class, () -> small.intersectionSize(mask));
        assertThrows(IllegalArgumentException.class, () -> new BitSet(0).intersectionSize(new BitSet(1)));
        var error = assertThrows(IllegalArgumentException.class, () -> small.or(mask));
        assertTrue(error.getMessage().contains("2"));
        assertTrue(error.getMessage().contains("3"));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 63, 64, 65, 127, 128, 129, 513})
    void mutationsMatchTheJdkAndMaintainCardinality(int capacity) {
        var random = new Random(9631 + capacity);
        var set = new BitSet(capacity);
        var bits = new java.util.BitSet(capacity);
        for (int step = 0; step < 500; step++) {
            int index = random.nextInt(capacity);
            int end = random.nextInt(index, capacity + 1);
            switch (random.nextInt(12)) {
                case 0 -> {
                    assertEquals(!bits.get(index), set.add(index));
                    bits.set(index);
                }
                case 1 -> {
                    assertEquals(bits.get(index), set.remove(index));
                    bits.clear(index);
                }
                case 2 -> {
                    set.flip(index);
                    bits.flip(index);
                }
                case 3 -> {
                    set.add(index, end);
                    bits.set(index, end);
                }
                case 4 -> {
                    set.remove(index, end);
                    bits.clear(index, end);
                }
                case 5 -> {
                    set.flip(index, end);
                    bits.flip(index, end);
                }
                case 6 -> {
                    set.clear();
                    bits.clear();
                }
                case 7 -> {
                    set.removeIf(i -> i % 2 == 0);
                    for (int i = 0; i < capacity; i += 2) {
                        bits.clear(i);
                    }
                }
                default -> {
                    var other = new BitSet(capacity);
                    other.add(index, end);
                    var mask = new java.util.BitSet(capacity);
                    mask.set(index, end);
                    int before = bits.cardinality();
                    switch (random.nextInt(4)) {
                        case 0 -> {
                            bits.or(mask);
                            assertEquals(bits.cardinality() != before, set.addAll(other));
                        }
                        case 1 -> {
                            bits.and(mask);
                            assertEquals(bits.cardinality(), set.intersectionSize(other));
                            assertEquals(bits.cardinality() != before, set.retainAll(other));
                        }
                        case 2 -> {
                            bits.andNot(mask);
                            assertEquals(bits.cardinality() != before, set.removeAll(other));
                        }
                        case 3 -> {
                            bits.xor(mask);
                            set.xor(other);
                        }
                    }
                }
            }

            assertEquals(bits.cardinality(), set.size());
            assertEquals(bits.isEmpty(), set.isEmpty());
            assertEquals(bits.nextSetBit(index), set.nextSetBit(index));
            assertEquals(bits.previousSetBit(index), set.previousSetBit(index));
            int nextClear = bits.nextClearBit(index);
            assertEquals(nextClear < capacity ? nextClear : -1, set.nextClearBit(index));
            assertEquals(bits.previousClearBit(index), set.previousClearBit(index));
            var expected = new HashSet<Integer>();
            for (int i = bits.nextSetBit(0); i >= 0; i = bits.nextSetBit(i + 1)) {
                expected.add(i);
            }
            assertEquals(expected, set);
            assertEquals(expected.hashCode(), set.hashCode());
        }
    }
}
