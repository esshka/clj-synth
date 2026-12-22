(ns cljjev.env
  "Pools read off a spec (tests, names, literals, parameter kinds), and the scope of a
  hole derived from its path."
  (:require [clojure.string :as str]
            [cljjev.catalog :as catalog]
            [cljjev.tree :as tree]))

(def ^:private stop-words
  (set (str/split "a an the of to in on at and or is are be that which with for from by as it
                   its this write define implement create make function returns return given
                   compute computes calculate recursive recursively using use should takes take
                   clojure fn true false nil"
                  #"\s+")))

(def ^:private default-locals ["n" "x" "xs" "acc" "result" "i" "coll"])
(def ^:private default-numbers ["0" "1" "2" "3" "-1" "10"])
(def ^:private max-spec-locals 8)

(defn spec-error?
  "Returns true if e was thrown because a spec or a test form is not usable."
  [e]
  (= ::spec (:type (ex-data e))))

(defn- fail [msg]
  (throw (ex-info msg {:type ::spec})))

(defn- form-end
  "Returns the index after the bracket that closes the one at start, or nil if none does.
  Brackets in strings and character literals do not count."
  [text start]
  (loop [i start depth 0 in-string false]
    (when (< i (count text))
      (let [ch (nth text i)]
        (cond
          (= ch \\) (recur (+ i 2) depth in-string)
          (= ch \") (recur (inc i) depth (not in-string))
          in-string (recur (inc i) depth true)
          (= ch \() (recur (inc i) (inc depth) false)
          (and (= ch \)) (= depth 1)) (inc i)
          (= ch \)) (recur (inc i) (dec depth) false)
          :else (recur (inc i) depth false))))))

(defn- test-texts
  "Returns the top-level (= ...) forms of text. A bracket of the prose that never closes is
  skipped, but a test that never closes is an error."
  [text]
  (loop [i 0 out []]
    (if-let [start (str/index-of text "(" i)]
      (let [end (form-end text start)
            test? (re-find #"^\(=\s" (subs text start))]
        (cond
          (and end test?) (recur end (conj out (subs text start end)))
          end (recur end out)
          test? (fail (str "test form is not closed: " (subs text start)))
          :else (recur (inc start) out)))
      out)))

(defn- check-test
  "Returns t if it reads as one form."
  [t]
  (let [forms (try (tree/read-all t)
                   (catch Exception e (fail (str "bad test form " t ": " (ex-message e)))))]
    (when-not (= 1 (count forms))
      (fail (str "expected one test form, got " (count forms) ": " t)))
    t))

(defn- own-name?
  "Returns false for a name a test only calls around the function, as in (vec (squares 2)):
  one of clojure.core, a qualified one, or a Java method."
  [n]
  (not (or (re-find #"[./]" n) (ns-resolve 'clojure.core (symbol n)))))

(defn- calls
  "Returns [name argument-nodes] for every call to a function Clojure does not know."
  [node]
  (when (tree/branch? node)
    (concat (when (and (tree/head node) (not (catalog/known (tree/head node))))
              [[(tree/head node) (vec (rest node))]])
            (mapcat calls node))))

(defn arguments
  "Returns the argument nodes of every call of the function name in the tests of pools."
  [pools name]
  (for [t (:tests pools)
        form (tree/read-all t)
        [n args] (calls form)
        :when (= n name)]
    args))

(defn- kind [node]
  (cond
    (or (vector? node) (= (tree/head node) "quote")) "seq"
    (number? node) "num"
    (boolean? node) "bool"
    :else "any"))

(defn- param-kinds
  "Returns, per argument position, the one kind every test value has, else any."
  [args-seen]
  (vec (for [k (range (count (first args-seen)))
             :let [kinds (set (map #(kind (nth % k)) args-seen))]]
         (if (= 1 (count kinds)) (first kinds) "any"))))

(defn extract
  "Returns the pools for spec: its (= ...) forms plus extra-tests become tests, and
  the tests fix the function name, arity and parameter kinds. Names and numbers in
  the prose become the only identifiers and literals on offer."
  [spec extra-tests]
  (let [spec-tests (test-texts spec)
        prose (reduce #(str/replace %1 %2 " ") spec spec-tests)
        tests (mapv check-test (concat spec-tests extra-tests))
        seen-calls (for [t tests form (tree/read-all t) c (calls form)] c)
        called (vec (distinct (map first seen-calls)))
        args-of (fn [n] (for [[m args] seen-calls :when (= m n)] args))
        arity (into {} (for [n called
                             :let [a (set (map count (args-of n)))]
                             :when (= 1 (count a))]
                         [n (first a)]))
        tokens (distinct (re-seq #"[a-z][a-z0-9-]*[?!]?" (str/lower-case prose)))
        words (remove #(or (stop-words %) (catalog/known %)) tokens)
        ;; bigint: the reader takes 010 for octal and rejects 08
        numbers (map (comp str bigint) (re-seq #"(?<![\w.])-?\d+(?![\w.])" prose))
        ;; single letters stay: "a and b" names params even though "a" is a stop word
        spec-locals (->> tokens
                         (filter #(and (or (= 1 (count %)) (not (stop-words %)))
                                       (not (catalog/known %))
                                       (not ((set called) %))))
                         (take max-spec-locals))]
    {:prose (str/join " " (str/split (str/trim prose) #"\s+"))
     :tests tests
     ;; function name candidates; a core name counts when the tests call nothing else
     :names (vec (or (seq (filter own-name? called)) (seq called) (seq words) ["f"]))
     ;; function name -> argument count, when every test call agrees
     :arity arity
     ;; function name -> kind of each argument (num seq bool any), from the test values
     :param-kinds (into {} (for [n (keys arity)] [n (param-kinds (args-of n))]))
     ;; function name -> kind of its value: the side of each (= a b) that is not the call
     :returns (into {} (for [n (keys arity)
                             :let [kinds (set (for [t tests
                                                    form (tree/read-all t)
                                                    :when (= (tree/head form) "=")
                                                    :let [[_ a b] form]
                                                    [call want] [[a b] [b a]]
                                                    :when (= (tree/head call) n)]
                                                (kind want)))]]
                         [n (if (= 1 (count kinds)) (first kinds) "any")]))
     ;; function name -> [a test call, its argument texts]
     :examples (into {} (for [n (keys arity) :let [args (first (args-of n))]]
                          [n [(tree/flat (apply list (symbol n) args)) (mapv tree/flat args)]]))
     ;; param and binding name candidates
     :locals (vec (distinct (concat spec-locals default-locals)))
     :lits (into (mapv #(vector % "num") (distinct (concat default-numbers numbers)))
                 [["true" "bool"] ["false" "bool"] ["nil" "any"] ["[]" "seq"]])}))

(defn with-library
  "Returns pools with library on offer: solved functions as {:name :params :kinds :returns
  :doc}. Their names are no longer free for the new function or its locals."
  [pools library]
  (let [taken (set (map :name library))]
    (when (every? taken (:names pools))
      (fail (str "an earlier spec already defines " (str/join ", " (:names pools)))))
    (-> pools
        (update :names #(vec (remove taken %)))
        (update :locals #(vec (remove taken %)))
        (assoc :library (vec library)))))

(defn- syms [items]
  (mapv str (filter symbol? items)))

(defn- step
  "Returns the scope s after descending from its node into child i."
  [{:keys [node parent tail] :as s} i]
  (let [s (assoc s :defn-body false :node (nth node i))]
    (if (vector? node)
      (cond-> (assoc s :tail false)
        ;; an init sees only the names bound before it
        (#{"let" "loop" "if-let"} parent)
        (update :scope into (syms (take-nth 2 (take (max (dec i) 0) node)))))
      (let [parent (tree/head node)
            last-i (dec (count node))
            s (-> s (update :depth inc) (assoc :parent parent))
            bound (fn [k] (when (vector? (nth node k nil)) (nth node k)))]
        (case parent
          ("defn" "fn")
          (let [p (if (= parent "defn") 2 1)
                params (when (> i p) (some-> (bound p) syms))]
            (if params
              (cond-> (-> s
                          (update :scope into params)
                          (assoc :arity (count params) :tail true :defn-body (= parent "defn")))
                (= parent "defn") (assoc :defn-params params))
              (assoc s :tail false)))

          ("let" "loop")
          (if-let [names (when (>= i 2) (some->> (bound 1) (take-nth 2) syms))]
            (cond-> (-> s (update :scope into names) (assoc :tail (and tail (= i last-i))))
              (= parent "loop") (assoc :arity (count names)))
            s)

          ;; the name exists only in the then branch
          "if-let" (cond-> (assoc s :tail (and tail (contains? #{2 3} i)))
                     (and (= i 2) (bound 1)) (update :scope into (syms (take-nth 2 (bound 1)))))
          "if" (assoc s :tail (and tail (contains? #{2 3} i)))
          "cond" (assoc s :tail (and tail (even? i)))
          ("do" "when") (assoc s :tail (and tail (= i last-i)))
          (assoc s :tail false))))))

(defn context
  "Returns the scope at path in tree: locals (innermost first), the function being
  written, tail position, recur arity, depth, and which defn params are unshadowed."
  [tree path]
  (let [[_ name-node params-node] (when (seq? tree) tree)
        fname (when (and (= (tree/head tree) "defn") (symbol? name-node)) (str name-node))
        functions (if (and fname (vector? params-node)) {fname (count params-node)} {})
        {:keys [scope tail arity depth defn-body defn-params]}
        (reduce step {:scope [] :tail true :arity nil :depth 0 :defn-body false
                      :node tree :parent nil :defn-params []}
                path)
        ;; defn params come first in scope; a later entry with the same name shadows
        last-at (into {} (map-indexed (fn [k n] [n k]) scope))]
    {:locals (vec (distinct (rseq scope)))
     :functions functions ; name -> arity
     :fname fname
     :tail tail
     :recur-arity arity
     :depth depth ; enclosing lists
     :defn-body defn-body
     :params (into {} (for [[k n] (map-indexed vector defn-params) ; param -> position
                            :when (< (last-at n) (count defn-params))]
                        [n k]))}))
