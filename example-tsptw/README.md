# [TSPTW](https://doi.org/XXXXX)

## Abstract
Paper abstract or summary of the article submitted.

## Authors
Authors involved in this work and their respective contributions:
- Person1.
- Person2.
## Datasets

Instances are categorized in different datasets inside the 'instances' folder. 
Instances have been downloaded from https://lopez-ibanez.eu/tsptw-instances.


### Instance format

(Explain instance format so other users may easily use them even if not using your code.)


## Compiling

You can compile and build an executable artifact of this project using Maven and Java 25:
```text
mvn clean package
```

## Executing

Executable artifacts are generated inside the `target` directory. For ease of use, there is an already executable JAR inside the target folder.
To review a full list of configurable parameters, see the `application.yml`, or review the [configuration section of the Mork documentation](https://docs.mork-optimization.com/en/latest/features/config/).

Example 1: execute default experiment with the default set of instances
```text
java -jar target/TSPTW.jar 
```

Example: execute the IteratedGreedyExperiment using a different set of instances, located inside the `newinstances` folder.
```
java -jar target/TSPTW.jar --instances.path.default=newinstances --solver.experiment=IteratedGreedyExperiment
```

## LMask TSPTW-500 instances

`instances/LMask500.zip` contains 128 published hard instances with 500 nodes
(499 customers and depot 0). Each ZIP member uses the existing text layout:
node count, a full distance matrix, then one release/deadline pair per node.

Source: [LMask dataset](https://github.com/optsuite/LMask/blob/bfacb039d7b1443d77060efca595ed7721f12f80/data/random/tsptw/test/tsptw500_test_hard_seed2025.npz),
from [Li et al., LMask: Learn to Solve Constrained Routing Problems with Lazy Masking](https://arxiv.org/abs/2505.17938).
Original NPZ SHA-256: `f2472ff70ecfb5bea6446e2fef5aac6d0118407e14247b4f5c1bb780327be76c`.

Conversion preserves instance/node order and the exact stored time-window values.
Distances are symmetric Euclidean distances computed in double precision from
the published float32 coordinates; service times are zero. No scaling or integer
rounding is applied. Double-precision distance evaluation can differ slightly
from the original framework's float32 arithmetic.

To reproduce from the project directory (Python with NumPy required):

```sh
mkdir -p tmp-new-instances/lmask
curl -L --fail https://raw.githubusercontent.com/optsuite/LMask/bfacb039d7b1443d77060efca595ed7721f12f80/data/random/tsptw/test/tsptw500_test_hard_seed2025.npz -o tmp-new-instances/lmask/tsptw500_test_hard_seed2025.npz
python3 scripts/convert_lmask.py tmp-new-instances/lmask/tsptw500_test_hard_seed2025.npz instances/LMask500.zip --manifest tmp-new-instances/lmask/conversion.json
```

## Cite

Consider citing our paper if used in your own work:
(Fill with the references to your own published work)

### DOI
https://doi.org/XXXXXXX

### Bibtex
```bibtex
@article{
...
}
```

## Powered by MORK (Metaheuristic Optimization framewoRK)
| ![Mork logo](https://user-images.githubusercontent.com/55482385/233611563-4f5c91f2-af36-4437-a4b5-572b6655487a.svg) | Mork is a Java framework for easily solving hard optimization problems. You can [create a project](https://generator.mork-optimization.com/) and try the framework in under one minute. See the [documentation](https://docs.mork-optimization.com/en/latest/) or the [source code](https://github.com/mork-optimization/mork). |
|--|--|
