package es.urjc.etsii.grafo.benchmarks;

import es.urjc.etsii.grafo.util.collections.BitSet;
import org.openjdk.jmh.annotations.*;
import org.openjdk.jmh.infra.Blackhole;

import java.util.concurrent.TimeUnit;

/** Bulk operations include a fresh target copy so each invocation changes the same bits. */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 10, time = 1)
@Fork(3)
@State(Scope.Thread)
public class BitSetBenchmark {
    private BitSet even;

    @Setup
    public void setup(BenchmarkData data) {
        even = new BitSet(data.universeSize);
        for (int i = 0; i < data.universeSize; i += 2) {
            even.add(i);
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
}
