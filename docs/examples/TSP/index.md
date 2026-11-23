---
title: Travelling Salesman Problem (TSP)
description: Guided step-by-step example for implementing a solver for the Travelling Salesman Problem (TSP) with Mork
icon: fontawesome/solid/suitcase
---
# Step-by-step example for the Travelling Salesman Problem (TSP) with Mork

## What is the Travelling Salesman Problem?

Given a set of cities and the distances between them, the travelling salesman problem asks for the shortest route that
visits every city exactly once and returns to its starting city. It is an NP-hard combinatorial optimization problem.

![Example of the TSP problem](img/introduction.jpeg)

Image from [The Trials And Tribulations Of The Traveling Salesman](https://medium.com/basecs/the-trials-and-tribulations-of-the-traveling-salesman-56048d6709d).

!!! note

    After finishing this tutorial, you will have a ready to use TSP solver. A working copy is available in the repository [`example-tsp` module](https://github.com/mork-optimization/mork/tree/master/example-tsp).


## 1. Environment set up

### 1.1 Prerequisites

- Java 25 LTS or a more recent version. 
- An IDE, such as [IntelliJ IDEA](https://www.jetbrains.com/idea/), or Visual Studio Code
- Maven is used but you do not need to manually install it, as the projects includes a Maven wrapper than can be used as `.\mvnw.cmd` in Windows or `./mvnw` in Linux or Mac.
  

> 💡 *Tip:* Use SDKMAN to easily manage your JDKs and SDKs. Have a look to the official *[web page](https://sdkman.io/)*.

### 1.2 Download problem instances

In order to test the proposed algorithms for the TSP we will use the standard instances for the problem, that can be
easily obtained from *[TSPLIB](http://elib.zib.de/pub/mp-testdata/tsp/tsplib/tsplib.html)*.


!!! abstract "What is TSPLIB?"
    *[TSPLIB](http://elib.zib.de/pub/mp-testdata/tsp/tsplib/tsplib.html)* is a library of sample instances for the TSP  (and
    related problems) from various sources and of various types. Particularly, we will use
    the *[TSPLIB Symmetric Traveling Salesman Problem Instances](https://raw.githubusercontent.com/pdrozdowski/TSPLib.Net/refs/heads/master/TSPLIB95/tsp/index.html)*. For the moment, you will only need to download the following
    files: [berlin52](https://raw.githubusercontent.com/pdrozdowski/TSPLib.Net/refs/heads/master/TSPLIB95/tsp/berlin52.tsp),
    [eil101](https://raw.githubusercontent.com/pdrozdowski/TSPLib.Net/refs/heads/master/TSPLIB95/tsp/eil101.tsp),
    [ch130](https://raw.githubusercontent.com/pdrozdowski/TSPLib.Net/refs/heads/master/TSPLIB95/tsp/ch130.tsp)
    and [st70](https://raw.githubusercontent.com/pdrozdowski/TSPLib.Net/refs/heads/master/TSPLIB95/tsp/st70.tsp).



### 1.3 Using the quick start project generator

Go to *[https://generator.mork-optimization.com/](https://generator.mork-optimization.com/)*, set "TSP" in the Project Name field
and click on generate your project. In a few seconds you will be able to download your project. Then, extract the zip
file and import it in your favorite IDE.


!!! tip  "💡 *Tip:*"
    Some IDEs, allow you to select the `pom.xml` file when you select the option to import an existing project. If such a possibility exists, we highly recommend **importing the project as a maven project**. Some examples of how to import a [Maven](https://maven.apache.org/) project in the most important editors can be found in: [Eclipse](https://www.eclipse.org/m2e/), [IntelliJ](https://www.jetbrains.com/help/idea/maven-importing.html), or [NetBeans](https://netbeans.apache.org/wiki/MavenBestPractices.asciidoc).


Valid project names start with an Uppercase letter followed by
any alphanumeric characters or underscores, without spaces.


### 1.4 A quick look

The project is organized in the following folders

- 📁 **.run**

If you are using  [IntelliJ](https://www.jetbrains.com/idea/), you might have noticed that there are two default
configuration files: `Performance.run.xml` and `Validation.run.xml`. The main difference between both run configurations
is whether the assertions are enabled. In validation mode, assertions try to check the correctness of the problem implementation, by detecting common mistakes.
For more information see the specific doc page about [MorK validations](../../features/validations.md) and [the official Java documentation](https://docs.oracle.com/javase/8/docs/technotes/guides/language/assert.html).
You may run your own run configurations, the main class is located at `es.urjc.etsii.grafo.<problemname>.Main` by default.

- 📁 **docker** :

Docker template and helper scripts to easily build, run and deploy your application using containers. For a detailed description, see [MorK containers](../../features/docker.md).

- 📁 **instances**

This folder should contain everything related with the instances of the problem. In this case, since we are tackling
the TSP, this folder will contain the TSP instances. Therefore, you should put the downloaded instances (`*.tsp` files) from [TSPLIB Symmetric Traveling Salesman Problem Instances](https://raw.githubusercontent.com/pdrozdowski/TSPLib.Net/refs/heads/master/TSPLIB95/tsp/index.html) in this folder.

- 📁 **src/main/java/es.urjc.etsii.grafo.tsp**
    - 📁 **algorithms**: algorithmic components, i.e, constructive, local search, metaheuristics, etc.
    - 📁 **experiments**: defines experiments to execute to test the proposed algorithms and strategies.
    - 📁 **model**: contains the basic elements of the studied problem: solution, instance, etc.
    - 📁 **visualization**: captures city coordinates and route order for the solution inspector.
- 📁 **src/main/resources**
    - 📁 **irace**: irace is a software package that implements a number of automatic configuration procedures.
    - 📁 **static**: generated dashboard assets. Rebuild these from frontend source; do not edit compiled JavaScript.
    - 📝 application.yml: this file contains the global configuration of the project, such as which experiment should be
      executed, which instances should be used, among others. For a detailed configuration description, see [MorK configuration](../../features/config.md).
- 📁 **frontend/src/custom**: project-owned solution visualizers and registration. In this repository, the shared build toolchain is in `template/frontend`.
- 📁 **src/test**: similar to src/main but contains tests for the project, and related resources.
- 📝 .gitignore: this file tells Git which files to ignore when pushing your project to [GitHub](https://github.com/) or any other remote server.
- 📝 pom.xml: Maven configuration file, contains the project description and its dependencies. 

## 2. Reading instances

This Mork project aims to approach the Traveling Salesman Problem (TSP). Given a set of points, (that can be considered
as locations or cities), the TSP consists in finding a roundtrip of minimal total length visiting each node exactly once. In
this section you will learn, what an instance is, how to define an instance of the problem, and how to read an instance
from a file.

A problem instance contains all the input data needed to create solutions for a problem. Focusing on the problem at hand, an instance represents a map of cities or locations, all of them connected to each other. In this particular problem, all locations are defined by x/y coordinates.

At this point, you should have downloaded the instance
files ([berlin52.tsp](https://raw.githubusercontent.com/pdrozdowski/TSPLib.Net/refs/heads/master/TSPLIB95/tsp/berlin52.tsp)
, [eil101](https://raw.githubusercontent.com/pdrozdowski/TSPLib.Net/refs/heads/master/TSPLIB95/tsp/eil101.tsp)
, [ch130](https://raw.githubusercontent.com/pdrozdowski/TSPLib.Net/refs/heads/master/TSPLIB95/tsp/ch130.tsp)
and [st70](https://raw.githubusercontent.com/pdrozdowski/TSPLib.Net/refs/heads/master/TSPLIB95/tsp/st70.tsp)), and placed them at the instance folder of the project.

Have a look to any of those four files. The structure is the same for each of them. Example:
```text
NAME : <name>
TYPE : TSP
COMMENT : <description>
DIMENSION : <number of cities>
EDGE_WEIGHT_TYPE : EUC_2D
NODE_COORD_SECTION
1 <x> <y>
2 <x> <y>
...
EOF
```

Particularly, these files have the 
following` <keyword>:<value>` structure, where `<keyword>` denotes an alphanumerical keyword and `<value>` denotes 
alphanumerical or numerical data:

- NAME : `<string>` // Identifies the data file.
- TYPE : `<string>` // Specifies the type of the data. In this case will be TSP.
- COMMENT :` <string>` // Additional comments.
- DIMENSION : `<integer>` // Number of its nodes (cities, locations, etc.)
- EDGE WEIGHT TYPE : `<string>` // Specifies how the edge weights (or distances) are given.
- NODE COORD SECTION :   `<integer> <real> <real>` // Node coordinates are given in this section.

Notice that the five instances selected have EDGE WEIGHT TYPE = EUC_2D, which means that the distance between two
points _i_ and _j_ is computed using the [Euclidean distance](https://en.wikipedia.org/wiki/Euclidean_distance): 

$$
{\displaystyle d(i,j)={\sqrt {(j_{1}-i_{1})^{2}+(j_{2}-i_{2})^{2}}}.}
$$

If you are interested in a deep description of the instances to test the proposed algorithm with other type of instance,
have a look to the [TSPLIB documentation](http://comopt.ifi.uni-heidelberg.de/software/TSPLIB95/tsp95.pdf).

Then, open file `TSPInstance.java` located in `src/main/java/es/urjc/etsii/grafo/tsp/model` (the project name is lowercased in the package path). This class will represent 
an instance of the problem, i.e., a list of x/y coordinates. Therefore, we will carry out the following tasks:

- Define a structure that represents 2D coordinates.
- Define an attribute (in the `TSPInstance` class) that represents the list of locations and the distance between locations.
- Implement the class constructor and getter methods.

Try it yourself, and compare it with our code (there is more than one possible implementation, everyone thinks different!)

The resultant class could be something similar to:

```  
public class TSPInstance extends Instance {  
  
  /**  
   * List of coordinates 
   */  
   private final Coordinate[] locations;  
  
  
  /**  
   * Distance between all coordinates 
   */  
   private final double[][] distances;  
  
  /**  
   * Constructor 
   * @param name name of the instance  
   * @param locations list of coordiantes  
   */  
   protected TSPInstance(String name, Coordinate[] locations, double[][] distances) {  
      super(name);  
      this.locations = locations;  
      this.distances = distances;  
  }  
   
  /**  
   * Get the list of locations 
   * @return list of locations  
   */  
   public Coordinate[] getLocations() {  
      return locations;  
  }  
  
  /**  
   * Get the number of locations of the instance 
   * @return number of locations  
   */  
   public int numberOfLocations() {  
      return locations.length;  
   }  
  
  /**  
   * 2D coordinate 
   */  
   public record Coordinate(double x, double y) {}  
  
  
  /**  
   * Get coordinate of a specific location (that represents a city, place, facility...) * * @param id of the location  
   * @return the location coordinate  
   */  
   public Coordinate getCoordinate(int id) {  
      return this.locations[id];  
  }  
  
  
  /**  
   * Return the euclidean distance between two locations i and j. * * @param i first location  
   * @param j second location  
   * @return the euclidean distance  
   */
   public double getDistance(int i, int j) {  
      return this.distances[i][j];  
   }  
   
}
```  

> 💡 _Tip_: is this the first time you have come across record? You don't know what you're missing!! Record classes, which are a special kind of class, help to model plain data aggregates with less ceremony than normal classes. Have a look to the [Java documentation](https://docs.oracle.com/en/java/javase/16/language/records.html) abut record classes.


!!! danger "IMPORTANT"
    After exiting the instance constructor method, the instance **must be immutable**.
    The instance class should never implement setter methods. All mutable data must be in the solution class.

Next, lets move on to the `TSPInstanceImporter.java` file. This class responsibility is generating problem instances given
some files. To this end, we will need to implement the method: `importInstance(BufferedReader reader, String filename)`. 
This method receives as input parameters the buffered reader, managed by the framework, and the filename, returning the constructed instance.
Considering the TSP instance file structure, we will need to read the file line by line,
storing the list of coordinates and the distance between each pair of coordinates, and finally, calling the instance constructor. The
resultant class will be the following:

```java
public class TSPInstanceImporter extends InstanceImporter<TSPInstance> {

    @Override
    public TSPInstance importInstance(BufferedReader reader, String filename) throws IOException {
        Scanner sc = new Scanner(reader).useLocale(Locale.US);
        String name = sc.nextLine().split(":")[1].trim();
        String type = sc.nextLine().split(":")[1];
        String comment = sc.nextLine().split(":")[1];
        int dimension = Integer.parseInt(sc.nextLine().split(":")[1].trim());
        String edgeWeightType = sc.nextLine().split(":")[1];
        String nodeCoordSection = sc.nextLine();
        TSPInstance.Coordinate[] locations = new TSPInstance.Coordinate[dimension];
        while (!sc.hasNext("EOF")) {
            int id = sc.nextInt() - 1;
            double x = sc.nextDouble();
            double y = sc.nextDouble();
            locations[id] = new TSPInstance.Coordinate(x, y);
        }
        double[][] distances = getMatrixOfDistances(locations);
        return new TSPInstance(name, locations, distances);
    }


    /**
     * Calculate all euclidean distances between all locations
     *
     * @param locations list of locations
     * @return a matrix of distances
     */
    private double[][] getMatrixOfDistances(TSPInstance.Coordinate[] locations) {
        var dimension = locations.length;
        double[][] distances = new double[dimension][dimension];
        for (int i = 0; i < dimension; i++) {
            for (int j = i+1; j < dimension; j++) {
                var distance = this.calculateEuclideanDistance(locations[i], locations[j]);
                distances[i][j] = distance;
                distances[j][i] = distance;
            }
        }
       return distances;
    }


    /**
     * Calculate the Euclidian distance of two given coordinates
     *
     * @param i first coordinate
     * @param j second coordinate
     * @return the euclidean distance between two coordiantes
     */
    public double calculateEuclideanDistance(TSPInstance.Coordinate i, TSPInstance.Coordinate j) {
        var di = i.x() - j.x();
        var dj = i.y() - j.y();
        return Math.sqrt((di * di) + (dj * dj));
    }
}
```

> 💡 _Tip_: You may use the BufferedReader as given, 
> or initialize a Scanner from the BufferedReader. 
> However, both approaches cannot be used at the same time 
> (i.e, sometimes reading from the buffered reader and sometimes from the scanner), 
> as it may result in missing input data.


## 3. Modelling solution

The next task is to define the TSP solution class. Solution classes contain mutable data that is modified while solving an instance. 
In the case of the TSP, the solution contains the order in which we will visit each of the cities or locations.
To define a solution in Mork we must edit the `TSPSolution` class. The objects of this class
represent the candidate solutions that are handled throughout the optimization algorithm developed. The simplest
implementation of a circular path is through an array of integers, where the index represents the order (or position) in
the path of the location (identified by the ID) referenced by that array index. While in this example we use an array,
as we must visit all locations and therefore the size is known, other times other data structures such as `HashSet` or `ArrayList` may be more appropriate. 
Choosing the most performant data structure is not trivial, and sometimes the most performant approach is using an unexpected data structure. 
Different alternatives can be tested and benchmarked to find the most efficient one.

```java

/**
 * Cached length of the path between all locations, for performance reasons
 */
private double distance;  

/**
 * Order of the locations in the path. 
 * The index represents the position in the path, and the value the location ID.
 */
private final int[] route;
```
    

The main methods of the `TSPSolution` class are the following:

### Constructors

By default, two constructors must be implemented. The first one initializes a solution given an instance. The second one
initializes a solution given another solution, and it is used for cloning data. For example:

```java
public TSPSolution(TSPInstance instance) {  
  super(instance);  
  this.route = new int[instance.numberOfLocations()];  
  Arrays.fill(route, -1);  // -1 means that the position is empty / unused
}
    
public TSPSolution(TSPSolution s) {  
   super(s);  
   this.route = s.route.clone();  
   this.distance = s.distance;  
}
```

### Objective function methods

We will also need a method to calculate the objective function of the solution. Usually, two different methods are implemented:

- `public double getScore()` : get the objective function of the solution. This procedure may behave like a getter method, returning cached score without performing any calculation.
- `public double recalculateScore()`: recalculate solution objective function. **Make sure this method does not have side effects** (a common mistake is updating caches while executing recalculateScore). If this method does have side effects, something that may happen is that two subsequent calls to `recalculateScore()` may return different results.

In this case, the objective function is the total distance of the path. Therefore, the implementation of these methods is
```java
public double getScore() {  
   return this.distance;  
}

public double recalculateScore() {  
   double distance = 0;  
   for (int i = 0; i < this.route.length; i++) {  
      var j = (i + 1) % this.route.length;  
      distance += this.getInstance().getDistance(route[i], route[j]);  
  }  
  return distance;  
}
```
Note that the `recalculateScore()` method is not updating the distance attribute, but returning the calculated value. Moreover, both method names can be changed to `getDistance()` and `recalculateDistance()` respectively, to better reflect the nature of the problem.

!!! question "Why have two implementations?"
    The first method should be used when the solution is not modified, and the objective function is requested. 
    This way, the objective function is calculated only once, and the result is cached.
    The second method is used when the solution is modified, and the objective function must be recalculated.
    In the next section, we will see how to update the objective function when the solution is modified incrementally.

### Move methods

While the solution class may contain all the necessary methods to operate and edit a solution,
when the number of possible operations increases we can end with an extremely big, complex and unmaintainable class.
In this case, we can split the solution class into different classes, each one containing a set of operations.
For example, we can create a class responsible for inserting new nodes, and another one for swapping nodes
(exchange the order of two locations, classic interchange movement), etc.

In this example, we will implement all required methods inside the solution class, and in a later section we will refactor the code to use neighborhoods and movements. swap and insert movements. 
```    
   /**  
    * Shuffle route 
    */
    public void shuffleRoute() {  
       ArrayUtil.shuffle(route);  
    }  
      
      
    /**  
     * Swap classical move: 
     * Swap the position in the route of two locations, given its actual positions. 
     * Example: actual route : [a,b,c,d,e,f], pi = 0,  pj= 1, resultant route= [b,a,c,d,e,f] 
     * Example: actual route : [a,b,c,d,e,f], pi = 1,  pj= 4, resultant route= [a,e,c,d,b,f] 
     * When the operation is performed, the objective function (this.distance) is updated
     * @param pi actual position of the location  
     * @param pj desired position  
     */
     public void swapLocationOrder(int pi, int pj) {  
        var i = this.route[pi];  
        var j = this.route[pj];  
        this.distance = this.distance - getDistanceContribution(pi) - getDistanceContribution(pj);  
        this.route[pi] = j;  
        this.route[pj] = i;  
        this.distance = this.distance + getDistanceContribution(pi) + getDistanceContribution(pj);  
    }  
      
      
    /**  
     * Insert classical move: 
     * Deletes a location from and array (given its position) and inserts it in the specified position. 
     * Example: actual route : [a,b,c,d,e,f], pi = 0,  pj= 1, resultant route= [b,a,c,d,e,f] 
     * Example: actual route : [a,b,c,d,e,f], pi = 1,  pj= 4, resultant route=[a,c,d,e,b,f] 
     * Example: actual route : [a,b,c,d,e,f], pi = 5   pj= 3, resultant route= [a,b,c,f,d,e] 
     * When the operation is performed, the objective function (this.distance) is updated * 
     * @param pi actual position of the location  
     * @param pj desired position  
     */
     public void insertLocationAtPiInPj(int pi, int pj) {  
        ArrayUtil.deleteAndInsert(this.route, pi, pj);  
        this.distance = this.recalculateScore();  
    }
```

!!! tip
    Take a look at the Javadocs of the util classes such as `CollectionUtil` and `ArrayUtil`, they may contain commonly used methods that are not implemented in the Java API. Are you missing some methods? Open an issue or submit a pull request!


## 4. Our first algorithms and experiments

In this section we will generate our first solutions for the TSP. To do so, we will perform the following tasks:

1. Implement a constructive that generates random solutions.
2. Define an experiment.
3. Run Mork: understanding the application.yml, the web interface and results.

### Constructive procedures

Constructive procedures are methods that generate solutions to a problem. To implement a constructive we are going to
use as an example the constructive procedure located in the `constructives` folder. Every constructive proposed for the
TSP must extend `Constructive<TSPSolution, TSPInstance>`.

A simple implementation of a randomized constructive is shown below:

```
    @Override
    public TSPSolution construct(TSPSolution solution) {
        for (int i = 0; i < solution.getInstance().numberOfLocations(); i++) {
            solution.setOrderOfLocation(i, i);
        }
        solution.shuffleRoute();
        solution.notifyUpdate();
        solution.setScore(solution.recalculateScore());
        return solution;
    }
```

### Define an experiment

Once the constructive procedure has been defined, let's define an experiment. Each of the experiments to be executed for the TSP should
be located in the 'experiments' folder and must extend the `AbstractExperiment<TSPSolution, TSPInstance>` class. To
define an experiment it is necessary to implement the method `getAlgorithms()`; which returns a list of algorithms. In
this case, we are only interested in testing a simple algorithm, a constructive procedure. Therefore, the resulting
experiment would look like this:

```
public class ConstructiveExperiment extends AbstractExperiment<TSPSolution, TSPInstance> {

    private final TSPConfig config;

    public ConstructiveExperiment(SolverConfig solverConfig) {
        this.config = solverConfig;
    }

    @Override
    public List<Algorithm<TSPSolution, TSPInstance>> getAlgorithms() {

        var algorithms = new ArrayList<Algorithm<TSPSolution, TSPInstance>>();

        algorithms.add(new SimpleAlgorithm<>(new TSPRandomConstructive()));

        return algorithms;
    }
}
```

### Run Mork

Before running Mork we need to review its configuration and check that they are correct. To do so, go to `application.yml` file, located at
`src/main/resources/`. This file contains a list of well-documented properties. In this case we are going to focus just on
some of them:

- `instances.path`: in this property the path of the location of the instances should be indicated (either a specific instance or a folder of instances, or even a folder with folders of instances). It is possible to indicate a path for each
  experiment. In this case we set `default: 'instances'`.
- `solver.experiments`: this property determines which experiment or experiments should be executed. To do so, you can optionally use
  a regex expression. For a single experiment execution, just specify the class name: `experiments: 'ConstructiveExperiment'`. 
- `solver.parallelExecutor`, `solver.nWorkers`: these properties determine the maximum of workers that will be used to execute the experiments.

Have a look to the rest of configuration parameters and feel free to change whatever you want. 
A more detailed explanation of how configuration works can be found at [this link](../../features/config.md).

Now we are ready to execute. Use your IDE to run the provided main method, IntelliJ should autodetect and create two configurations (Validation and Performance). You will see a lot of text and numbers in the console, don't worry, you can analyze them
carefully when the program finishes, it is not difficult to understand. While the algorithm is running, go
to *[http://localhost:8080/](http://localhost:8080/)* after building the frontend described in section 5.
The **Overview** tab shows execution progress, instance selection, algorithm statistics, scores, score distributions,
and score versus runtime.

> 💡 _Tip_: when all experiments finish, the web server stops. If you wish to keep the webserver running, set: `event.webserver.stopOnExecutionEnd: false` in the application.yml file.

When the execution ends, go to the results folder and check that an Excel file (*.xlsx) has been correctly generated. The
Excel file contains two sheets: a summary of the results and raw results. Particularly, the summary file should report
the following data (exactly the same, Mork experiments are fully reproducible)

|                | ScTSPRandomConstructive |                |         |                |
|----------------|-------------------------|----------------|---------|----------------|
| Instance names | Min. score              | Sum Total T(s) | hasBest | Min. %Dev2Best |
| berlin52       | 25944.86163             | 0.002271       | 1       | 0              |
| ch130          | 42393.82045             | 0.0022626      | 1       | 0              |
| eil101         | 3094.175908             | 0.0024924      | 1       | 0              |
| st70           | 3285.619063             | 0.0015071      | 1       | 0              |

### Local Searches

In this section you will be able to implement local search procedures and define more complex experiments. A local
search algorithm starts from a candidate solution and then iteratively moves to a neighbor solution. As an example, we
will define to classical neighborhood based on the swap and insert movement. To this end, we will perform the following
tasks:

1. Implement a neighborhood structure.
2. Implement the insert/swap operator.
3. Define a Local Search experiment.

#### Implement a neighborhood structure

A neighborhoods represents all potential solutions that can be reached for a given solution applying a movement. In general, Neighborhoods can be explored using two different strategies:

1. Eager exploration: Movements in this neighborhood are generated at once, using a list (`List<>`) of EagerMoves. Convenient, but may waste computer resources when the improve method is not a best improvement approach.
2. Lazy exploration:  Movements in this neighborhood are generated lazily under demand using `Streams` with Moves. Generate moves only when they need to be evaluated.

**Insert neighborhood**

To better explain eager exploration we are going to use the Insert classical move as an example. The insert operator consist
in removing a location from the route and insert it between other two locations (i.e., insert it at a specific position).

Have a look to the example depicted in the figure above. The location with ID=7 has been removed from the route, and it
is wanted to insert it between locations 2 and 3. The resulting route after the insertion is shown in the second array.
![insert](https://images.saymedia-content.com/.image/c_limit,cs_srgb,q_auto:eco,w_609/MTc0NDYxNTczNzExMDEzMjI0/c-standard-list-insert-examples.webp)

Given the insert operator, the neighborhood is defined as all possible insertions of all locations in any position of
the route. To this end, we first create a class named: `InsertNeighborhood` that must
extend `Neighborhood<InsertNeighborhood.InsertMove, TSPSolution, TSPInstance>`, and
where `InsertNeighborhood.InsertMove`is the insert move operator we have to define. Once the header of the class
has been defined, next task will be to implement the method `public ExploreResult<...> explore(TSPSolution solution)`. 
This method will generate all possible insert moves given a solution (i.e., insert all locations in each of the
positions of the route). A straightforward implementation is shown below:

```
    @Override
    public ExploreResult<InsertMove, TSPSolution, TSPInstance> explore(TSPSolution solution) {
        List<InsertMove> list = new ArrayList<>();
        for (int i = 0; i < solution.getInstance().numberOfLocations(); i++) {
            for (int j = 0; j < solution.getInstance().numberOfLocations(); j++) {
                list.add(new InsertMove(solution, i, j));
            }
        }
        return new ExploreResult<>(list);
    }
```

Next task is to implement the Insert move: `public static class InsertMove extends TSPBaseMove`.
Notice that this class has been nested inside the `InsertNeighborhood` class. As you may have noticed, the constructor of an
insert move receive tree parameters: the solution and two integers: the position in the route of the location to insert
in a desired position. Regardless of the type of movement intended, the following methods have to be
implemented:

- `TSPSolution _execute()`: execute the move, returning the modified solution. In our case, the solution will be modified in place.
- `double getValue()`: or any other method, as longs as it returns how much the score is going to change if this movements is applied to the solution. procedure calculates the difference between the value of the solution that would be obtained
  if the movement were carried out, and the value of the current target solution. 
- 
The easiest implementation of this class is depicted below.

```
    public static class InsertMove extends TSPBaseMove {

        final int pi;
        final int pj;

        /**
         * Constructor on an insert move. Given a solution, an insert move consist in inserting the the location of a position pi, into a position pj.
         *
         *
         * @param solution current solution
         * @param pi position of the location is going to be inserted into pj
         * @param pj position where the location of pi is going to be inserted
         */
        public InsertMove(TSPSolution solution, int pi, int pj) {
            super(solution);
            this.pi = pi;
            this.pj = pj;
            this.distanceDelta = calculateValue(solution);
        }

        @Override
        protected TSPSolution _execute(TSPSolution solution) {
            solution.insertLocationAtPiInPj(pi, pj);
            return solution;
        }

        private double calculateValue(TSPSolution solution){
            var s = solution.cloneSolution();
            s.insertLocationAtPiInPj(pi, pj);
            return s.getDistance() - solution.getDistance();
        }
```

In this example, `getValue()` performed the insert move in a cloned solution of the current one. Then it returns the
difference in the objective function value between the cloned one (the neighbor solution) and the current one. This
procedure is extremely inefficient. An efficient way to perform this calculation will evaluate just the part of the
solution that has changed after the move. We depict a more efficient approach in the swap move example.

**Swap neighborhood**

Movements in this neighborhood are generated lazily under demand
using [`Streams`](https://docs.oracle.com/javase/8/docs/api/java/util/stream/Stream.html). In this
neighborhood we will need to build an exhaustive stream to iterate over it. We will use the classical swap move operator
to define a Lazy Neighborhood. This move, exchange the position in the route of two locations, and can be easily
explained through the following picture.

![Swap in place](https://raw.githubusercontent.com/nickbalestra/nickbalestra.github.io/master/assets/images/swap-in-place.png)

The main difference between this neighborhood and the previous one is the way in which the movements are defined. In
this case, instead of generating a list of movements, we will define a Stream. The general idea of this neighborhood is that given a movement, 
the next movement can be generated (if it exists). In this way, movements are only generated if they are needed. How to do
it? First, we generate the Swap Neighborhood
class (`SwapNeighborhood extends Neighborhood<SwapNeighborhood.SwapMove, TSPSolution, TSPInstance>`) and implement
the explore method. This method need to generate only the initial `SwapMove` object.

```java
    public class SwapNeighborhood extends Neighborhood<SwapNeighborhood.SwapMove, TSPSolution, TSPInstance> {


    @Override
    public ExploreResult<SwapMove, TSPSolution, TSPInstance> explore(TSPSolution solution) {
        // Instead of using a double for loop like the insert, we are going to generate the movements lazily
//        List<SwapMove> swapMoves = new ArrayList<>();
//        for (int i = 0; i < solution.getInstance().numberOfLocations(); i++) {
//            for (int j = i + 1; j < solution.getInstance().numberOfLocations(); j++) {
//                swapMoves.add(new SwapMove(solution, i, j));
//            }
//        }
//        return ExploreResult.fromList(swapMoves);

        int nLocations = solution.getInstance().numberOfLocations();
        var stream =
                // Generate all possible swap origin point, from 0 to n-1
                IntStream.range(0, nLocations-1).boxed()
                        // For each origin point, generate all possible swap destination points: from starting point + 1 to n
                        .flatMap(i -> IntStream.range(i + 1, nLocations).mapToObj(j -> new SwapMove(solution, i, j)));

        int streamSize = nLocations * (nLocations - 1) / 2;
        return ExploreResult.fromStream(stream, streamSize);
    }

    public static class SwapMove extends TSPBaseMove {

        final int nLocations;
        final int pi;
        final int pj;

        public SwapMove(TSPSolution solution, int pi, int pj) {
            super(solution);
            this.nLocations = solution.getInstance().numberOfLocations();
            this.pi = pi;
            this.pj = pj;
            this.distanceDelta = calculateValue(solution);
        }

        private double calculateValue(TSPSolution solution) {
            var s = solution.cloneSolution();
            s.swapLocationOrder(pi, pj);
            return s.getDistance() - solution.getDistance();
        }

        @Override
        protected TSPSolution _execute(TSPSolution solution) {
            solution.swapLocationOrder(pi, pj);
            return solution;
        }

        @Override
        public String toString() {
            return String.format("Swap %s <-> %s", this.pi, this.pj);
        }
        // Omitted hashcode and equals generated by IntelliJ
    }
}
```


An example of the stream generated by this procedure, given an instance with locations A, B, C, D and E, starting with
the swap A <->B, will be the following: A <-> B, A <-> C, A <-> D, A <-> E, B <-> C, B <-> D, B <-> E, C <-> D, C <-> E,
D <-> E, and finally, `null`.

#### Local Search experiments

Defining a local search experiment is as easy as defining a constructive experiment. Copy the `ConstructiveExperiment` class
in the same folder and rename it to `LocalSearchExperiment`. Mork provides several local search variants:
`LocalSearchFirstImprovement`, `LocalSearchBestImprovement`, and `LocalSearchCachedBestImprovement`. The first one follows
a first improvement strategy, i.e., as soon as it finds a move that results on an improvement, it is executed. The second
one follows the best improvement strategy: it explores all solutions of a neighborhood and executes the best possible
move, the move that results in the best solution of the neighborhood. The cached best improvement variant explores the
full neighborhood to keep the best `N` moves, then tries to refresh those cached moves in later iterations before doing
another full exploration. Cached best improvement can only be used with moves that implement `RefreshableMove`. In this
experiment we are going to define 5 algorithms:

- Random constructive:
- Insert Neighborhood following a first and best improvement strategy
  - Swap Neighborhood following a first and best improvement strategy

```
public List<Algorithm<TSPSolution, TSPInstance>> getAlgorithms() {  
  var algorithms = new ArrayList<Algorithm<TSPSolution, TSPInstance>>();
  algorithms.add(new SimpleAlgorithm<>("Random", new TSPRandomConstructive()));  
  algorithms.add(new SimpleAlgorithm<>("Random-FI-Insert", new TSPRandomConstructive(),new LocalSearchFirstImprovement<>(new InsertNeighborhood())));  
  algorithms.add(new SimpleAlgorithm<>("Random-BI-Insert", new TSPRandomConstructive(),new LocalSearchBestImprovement<>(new InsertNeighborhood())));  
  algorithms.add(new SimpleAlgorithm<>("Random-FI-Swap", new TSPRandomConstructive(),new LocalSearchFirstImprovement<>(new SwapNeighborhood())));  
  algorithms.add(new SimpleAlgorithm<>("Random-BI-Swap", new TSPRandomConstructive(),new LocalSearchBestImprovement<>(new SwapNeighborhood())));  
  return algorithms;
}
```

Now is the moment to run this new experiment. Change the experiment property in the `application.yml` file and run it!
Remember to look to the interactive dashboard run in [localhost](http://localhost:8080/). Which is the best algorithm?

## 5. Visualizing solutions

The TSP example uses Mork's supported extension API. Java captures a small JSON snapshot of a retained best
solution; a standalone Angular component draws that snapshot as SVG inside the standard result inspector.
The drawing uses the instance's city coordinates and closes the route back to its first city. 

### 5.1 Capture the solution in Java

Add a Spring component implementing `SolutionViewProvider<TSPSolution, TSPInstance>` under the problem's
Java package. The example implementation is:

```java
--8<-- "example-tsp/src/main/java/es/urjc/etsii/grafo/tsp/visualization/TSPSolutionViewProvider.java"
```

`rendererId()` returns `tsp`, which must match the frontend registration. `describe()` returns a `cities` array of `{x, y}` objects, and a `tour` array of
zero-based city indices. The tour includes each city once; the frontend draws the closing edge.
The snapshot copies coordinates and route entries, so it does not depend on the solution still existing
when someone opens the dashboard.

### 5.2 Draw the route in a custom component

The component lives in `example-tsp/frontend/src/custom/solution-views/`:

```typescript
--8<-- "example-tsp/frontend/src/custom/solution-views/tsp-solution-view.ts"
```

The accompanying `tsp-route.ts` validates the finite coordinates, and route permutation.
It fits coordinates into an 800 × 500 SVG viewport with padding and equal scaling on both axes, including
negative, coincident, and collinear points. Invalid data produces an availability message rather than a
broken SVG. The component template connects the projected cities in tour order, marks the first city,
and provides a text visit order for accessibility. Displayed city numbers start at 1; JSON indices start
at 0. A TSP cycle has no special depot: the outlined city is simply the first entry in the stored route.

See the complete [TSP frontend source](https://github.com/mork-optimization/mork/tree/master/example-tsp/frontend/src/custom)
for the template, component-scoped styles, projection helper, and tests.

### 5.3 Register and build the example

Registration belongs in the project's `custom/configuration.ts`:

```typescript
--8<-- "example-tsp/frontend/src/custom/configuration.ts"
```
To regenerate the tsp frontend files you may run from the repository root:

```sh
cd template/frontend
npm ci
npm run typecheck:tsp
npm run test:tsp
npm run build:tsp
npm run verify:tsp
cd ../..
./mvnw -pl example-tsp -am package
```

For a standalone generated project, copy the TSP visualizer files into its existing `frontend/src/custom/`,
use relative public-API imports, register `tsp`, and run that project's `npm run build:static`. The
repository-only `build:tsp` target is not needed there. Adapt the Java package names to your project.

### 5.4 Run and inspect Berlin52

From `example-tsp`, run a small experiment (replace the JAR version with the one you built):

```sh
java -jar target/tsp-0.23-SNAPSHOT.jar \
  --instances.path.default=instances/small/berlin52.tsp \
  --solver.experiments=LocalSearchExperiment \
  --solver.repetitions=10 \
  --solver.seed=1234 \
  --solver.nWorkers=2 \
  --solver.benchmark=false \
  --solver.warmup.enabled=false \
  --event.webserver.stopOnExecutionEnd=false
```

Open [localhost:8080](http://localhost:8080/), select `berlin52.tsp` in **Overview**, and compare the algorithms.
This demonstration disables benchmarking and warmup for a quick preview; its timings are not a performance
benchmark. The screenshots below come from this experiment with five algorithms and ten repetitions each.

![Current Mork dashboard: score samples, best across repetitions, score distribution, and score versus runtime for Berlin52](img/dashboard.png)

Click **Best result** in the `RandomBIInsert` row to open the route. The result inspector also shows the
algorithm, seed, objective values, runtime, and time to best. The route itself is rendered from the captured
snapshot; it remains available while retained even after the Java solution is released.

![Current TSP solution visualizer showing the Berlin52 closed tour and selected result metadata](img/route.png)

## 6. _Irace_
!!! danger
    This section is outdated, and will be rewritten soon using the new Autoconfig module.
    We recommend to skip this section for now and use the [Autoconfig](../../features/autoconfig.md) guide instead.


In short, Irace is a software package that implements a number of automatic configuration procedures, that allows us to
easily tune our algorithms when manually testing each possible configuration is not viable. Irace is integrated in Mork,
so tuning your algorithms is extremely easy. More information in the guidelines provided in the published
article: ["The irace package: Iterated racing for automatic algorithm configuration"](https://doi.org/10.1016/j.orp.2016.09.002)
, or in the *irace* package
documentation: ["The irace Package: User Guide"](https://cran.r-project.org/web/packages/irace/vignettes/irace-package.pdf)
.

To implement irace, please, have a look to [the documentation](../../features/irace.md) for further details. Anyway, in
this section, we will explain how to implement irace for the TSP. Particularly, we will generate an experiment to
determine which is the best local search for the TSP:
First or Best improvement local search, and Insert or Swap Neighborhood. `LocalSearchCachedBestImprovement` can also be
tested in problems where the selected moves implement `RefreshableMove`.

1. Configure an irace experiment.
2. Define the parameters to test.
3. Adjusting scenario options.

### Configure an irace experiment

To configure an irace experiment it is needed to create a class that
extends `IraceAlgorithmGenerator<TSPSolution, TSPInstance>`. In a Mork project, just one class, and only one, can
extend `IraceAlgorithmGenerator`.

This class must implement the
method `public Algorithm<TSPSolution, TSPInstance> buildAlgorithm(IraceRuntimeConfiguration config)`, in charge of
generate an Algorithm based on `IraceRuntimeConfiguration` object. This object contains the configuration of the
experiment and will be defined in the next section. To obtain the configuration parameter, the
method `String getValue(String s)` have to be called. In this case, two parameters has to be defined: the strategy of
the local search (first or best; cached best is available for refreshable moves); and the neighborhood (insert or swap).

```
public class IraceExperiment extends IraceAlgorithmGenerator<TSPSolution, TSPInstance> {

    @Override
    public Algorithm<TSPSolution, TSPInstance> buildAlgorithm(IraceRuntimeConfiguration config) {

        var localSearchName = config.getValue("localsearch").orElseThrow();
        var localSearchStrategy = config.getValue("localSearchStrategy").orElseThrow();
        var localSearch = buildLocalSearch(localSearchName, localSearchStrategy);
        var constructive = new TSPRandomConstructive();
        return new SimpleAlgorithm<>(constructive, localSearch);
    }


    private LocalSearch<? extends Move<TSPSolution, TSPInstance>, TSPSolution, TSPInstance> buildLocalSearch(String localSearchName, String localSearchStrategy) {

        var neighborhood = switch (localSearchName) {
            case "insert" -> new InsertNeighborhood();
            case "swap" -> new SwapNeighborhood();
            default -> throw new IllegalArgumentException("Not implemented: " + localSearchName);
        };

        return switch (localSearchStrategy) {
            case "first" -> new LocalSearchFirstImprovement<>(false, neighborhood);
            case "best" -> new LocalSearchBestImprovement<>(false, neighborhood);
            default -> throw new IllegalArgumentException("Not implemented: " + localSearchStrategy);
        };
    }
}
```

### Define the parameters to test

Go to file `/resources/irace/parameters.txt`  and include at the end the two following lines:

```
## Configuration of the local searches
localsearch "localsearch=" c (swap, insert)
localSearchStrategy "localSearchStrategy=" c (first, best)
```

As you might have noticed, `localsearch` and `localSearchStrategy` matches with the lines:

```
var localSearchName = config.getValue("localsearch").orElseThrow();
var localSearchStrategy = config.getValue("localSearchStrategy").orElseThrow();
```

Be sure that you leave some empty lines at the end of the file (we don't why it crashes if there are no lines)

### Adjusting scenario options

Mork uses the default `scenario.txt` bundled with the `autoconfig` dependency. To customize it, copy the file from
`autoconfig/src/main/resources/irace/scenario.txt` to `src/main/resources/irace/scenario.txt` in your project. 
Some parameters you could modify are `maxExperiments` and `targetRunnerParallel`.
Keep `trainInstancesDir = ""` and `trainInstancesFile = "__TRAIN_INSTANCES_FILE__"` to use the training
instances configured in `application.yml`.

### Execute irace

The default R runner requires R and `Rscript` to be installed locally and
available on `PATH`. Then start the application with IRACE mode enabled:

```bash
java -jar your-application.jar --irace
```

Now, it's the moment when you wait up to a few hours until it ends. The time it takes to find the best configuration depends
on the number of instances specified, as well as it sizes and the number of experiments that will be carried out. After it finishes, you may see something similar to:

```
# Best configurations (first number is the configuration ID; listed from best to worst according to the sum of ranks):
 localsearch localSearchStrategy
 2       insert               first
 [...]
```

Great! Irace has determined that the best neighborhood strategy was 'First improvement', exploring the neighborhood of
the inserts. These results are consistent with our experimentation.

### Did you use irace?

Please, do not forget to cite the original paper where Manuel López-Ibañez _et al._ published it:

```
López-Ibáñez, M., Dubois-Lacoste, J., Cáceres, L. P., Birattari, M., & Stützle, T. (2016). The irace package: Iterated
racing for automatic algorithm configuration. Operations Research Perspectives, 3, 43-58.
```

## 7. Testing in Mork

#### Asserts

I'm sure you've spent hours in front of your code trying to find that 🤬 bug. For that reason, we consider that it is
important that any operation must be validated, and check that the implemented procedures perform the desired
behavior.  
And how can this be done in Mork? There are many ways, testing is one way, but in this case, we are talking about **asserts**. The keyword or reserved word **assert** is
used to state that at a certain point in the code a certain condition must be true. For example, if you write a method
that calculates the speed of a particle, you might assert that the calculated speed is less than the speed of light. Not
using it yet? Take a look at
the [official documentation](https://docs.oracle.com/javase/7/docs/technotes/guides/language/assert.html) and start
using it right now. Experience has shown that writing assertions while programming is one of the quickest and most
effective ways to detect and correct bugs. As an added benefit, assertions serve to document the inner workings of your
program, enhancing maintainability. By default, assertions are disabled at runtime. To enable assertions use
the `-enableassertions`, or `-ea`, as a program argument.
