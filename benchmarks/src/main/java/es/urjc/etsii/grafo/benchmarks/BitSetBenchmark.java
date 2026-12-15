package es.urjc.etsii.grafo.benchmarks;

import es.urjc.etsii.grafo.util.collections.BitSet;
import org.openjdk.jmh.annotations.*;
import org.openjdk.jmh.infra.Blackhole;

import java.util.SplittableRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;

/** In-place set algebra includes a fresh target copy so each invocation changes the same bits. */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 10, time = 1)
@Fork(3)
@State(Scope.Thread)
public class BitSetBenchmark {
    private BitSet even;
    private BitSet other;
    private BitSet destination;
    private long sum;
    private final IntConsumer accumulate = i -> sum += i;

    @Setup
    public void setup(BenchmarkData data) {
        even = new BitSet(data.universeSize);
        for (int i = 0; i < data.universeSize; i += 2) {
            even.add(i);
        }

        // Model a second adjacency row at the same density with independent neighbors.
        other = new BitSet(data.universeSize);
        destination = new BitSet(data.universeSize);
        var random = new SplittableRandom(43);
        while (other.size() < data.cardinality) {
            other.add(random.nextInt(data.universeSize));
        }
    }

    @Benchmark
    public int size(BenchmarkData data) {
        return data.bitSet.size();
    }

    @Benchmark
    public boolean isEmpty(BenchmarkData data) {
        return data.bitSet.isEmpty();
    }

    @Benchmark
    public int intersectionSizeViaCopy(BenchmarkData data) {
        return BitSet.intersection(data.bitSet, other).size();
    }

    @Benchmark
    public int intersectionSize(BenchmarkData data) {
        return data.bitSet.intersectionSize(other);
    }

    @Benchmark
    public long forEachCommonViaCopy(BenchmarkData data) {
        var it = BitSet.intersection(data.bitSet, other).intIterator();
        long total = 0;
        while (it.hasNext()) {
            total += it.nextInt();
        }
        return total;
    }

    @Benchmark
    public long forEachCommon(BenchmarkData data) {
        sum = 0;
        data.bitSet.forEachCommon(other, accumulate);
        return sum;
    }

    @Benchmark
    public BitSet intersection(BenchmarkData data) {
        return BitSet.intersection(data.bitSet, other);
    }

    @Benchmark
    public BitSet intersectionInto(BenchmarkData data) {
        destination.intersectionInto(data.bitSet, other);
        return destination;
    }

    @Benchmark
    public BitSet addAll(BenchmarkData data, Blackhole sink) {
        var target = even.clone();
        sink.consume(target.addAll(data.bitSet));
        return target;
    }

    @Benchmark
    public BitSet removeAll(BenchmarkData data, Blackhole sink) {
        var target = even.clone();
        sink.consume(target.removeAll(data.bitSet));
        return target;
    }

    @Benchmark
    public BitSet retainAll(BenchmarkData data, Blackhole sink) {
        var target = even.clone();
        sink.consume(target.retainAll(data.bitSet));
        return target;
    }

    @Benchmark
    public BitSet xor(BenchmarkData data) {
        var target = even.clone();
        target.xor(data.bitSet);
        return target;
    }
}
