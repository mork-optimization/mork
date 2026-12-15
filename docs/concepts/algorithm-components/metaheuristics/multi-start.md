# Multi-Start Algorithm

Multi-Start is a simple yet effective metaheuristic strategy that repeatedly generates and improves solutions, keeping track of the best solution found. It's one of the easiest metaheuristics to implement and often serves as a baseline for comparison.

## Algorithm Overview

Each start runs the wrapped algorithm. By default, Mork validates candidates until it finds the first valid solution. After that, it compares objectives first and validates only potential improvements. Ties, worse results and rejected improvements leave the incumbent unchanged and count as starts without improvement. Mork copies each new incumbent so the next start can reuse its working solution.

The time limit controls whether to start again. A feasible improvement returned by a start already in progress can still win after the limit. If all starts fail validation, Mork passes the last candidate to the caller for final validation so the failure reason is available.


## Algorithm outline

```mermaid
graph TD
    A[Start] --> B[Run wrapped algorithm]
    B --> C{No incumbent or better objective?}
    C -->|Yes| D{Passes active validator?}
    C -->|No| F[Leave best unchanged]
    D -->|Yes| E[Update Best Solution]
    D -->|No| F
    E --> G{Stopping Criteria?}
    F --> G
    G -->|No| B
    G -->|Yes| H[Return best or last candidate for final validation]
```
