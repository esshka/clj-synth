(ns cljjev.like
  "A reference: a known function that the new one must agree with. Code makes inputs of the
  kind the spec's examples show, the reference gives their values, and a program that
  passes its tests is compared on all of them. An input where the two differ becomes a test
  for the next search. This finds many wrong programs; it does not prove one right."
  (:require [clojure.java.io :as jio]
            [clojure.string :as str]
            [clojure.walk :as walk]
            [cljjev.batch :as batch]
            [cljjev.env :as env]
            [cljjev.generate :as g]
            [cljjev.tree :as tree]
            [cljjev.validate :as validate])
  (:import (java.util Random)))

(set! *warn-on-reflection* true)

(def ^:private draws 400)
(def ^:private max-cases 100)
;; cases Jev sees from the start; the rest only judge
(def ^:private shown 5)
(def ^:private searches 3)
;; at least this far from 0, so (fib 2) in a spec still gives inputs above 2
(def ^:private small 12)
(def ^:private large 1000000)
;; each runs in its own process
(def ^:private confirmed 6)

(defn- fail [msg]
  (throw (ex-info msg {:type :cljjev.env/spec})))

(defn- without-ns
  "Returns forms with an ns form replaced by its requires: every runner has its own
  namespace."
  [forms]
  (mapcat (fn [form]
            (if (= (tree/head form) "ns")
              (for [clause form :when (and (seq? clause) (= (first clause) :require))]
                (cons 'require (map #(list 'quote %) (rest clause))))
              [form]))
          forms))

(defn read-reference
  "Returns the forms of the Clojure file at path. Throws if it cannot be read, or if no Clojure
  runtime is installed to run it."
  [path]
  (when-not (.isFile (jio/file path))
    (fail (str "no reference file: " path)))
  (when-not (validate/runtime)
    (fail "a reference needs bb or clojure on PATH"))
  (try
    (vec (without-ns (tree/read-all (slurp path))))
    (catch Exception e
      (fail (str "cannot read " path ": " (ex-message e))))))

(defn defines?
  "Returns true if the reference forms define the function of spec."
  [forms spec]
  (let [name (first (:names (env/extract spec [])))]
    (boolean (some #(and (= (tree/head %) "defn") (= name (str (second %)))) forms))))

(defn- pick [^Random rng xs]
  (nth xs (.nextInt rng (count xs))))

(defn- items
  "Returns the items of a collection argument, [1 2] or (quote (1 2)), else nil."
  [x]
  (cond
    (vector? x) x
    (and (= (tree/head x) "quote") (sequential? (second x))) (second x)
    :else nil))

(defn- made
  "Returns an argument of the kind of those in seen. Numbers go below 0 only when a seen
  one does.
  ponytail: text, keywords and maps are only taken from seen; make new ones if specs use them."
  [^Random rng seen]
  (let [x (pick rng seen)
        inside (vec (mapcat items seen))]
    (cond
      (zero? (.nextInt rng 4))
      x

      (integer? x)
      (let [ints (filter integer? seen)
            top (if (.nextBoolean rng)
                  small
                  (long (min large (reduce max small (map #(* 2 (abs (bigint %))) ints)))))
            n (.nextInt rng (int (inc top)))]
        (if (and (some neg? ints) (.nextBoolean rng)) (- n) n))

      (and (items x) (seq inside))
      (vec (repeatedly (.nextInt rng 7) #(made rng inside)))

      (boolean? x)
      (.nextBoolean rng)

      :else x)))

(defn inputs
  "Returns distinct calls of the function of spec, as text, on made arguments. The same spec
  always gives the same calls. Empty when its tests do not fix an argument count."
  [spec extra-tests]
  (let [pools (env/extract spec extra-tests)
        name (first (:names pools))
        seen (when (pos? (get (:arity pools) name 0))
               (apply map vector (env/arguments pools name)))
        rng (Random. 0)]
    (if (empty? seen)
      []
      (vec (distinct (repeatedly draws #(tree/flat (apply list (symbol name) (mapv (partial made rng) seen)))))))))

(defn- each-alone
  "Returns the detail of test for each of bodies, forms run by themselves after forms, so a
  runaway costs one body."
  [forms bodies test]
  (map (comp :detail first)
       (batch/run-batch (for [body bodies]
                          (apply list 'do (concat forms [(list 'defn 'cljjev-body [] body)])))
                        [test])))

(defn- wanted
  "Returns a printed value as the text of code for it, or nil if it does not read back."
  [text]
  (when-let [[x] (try (tree/read-all text) (catch Exception _ nil))]
    (let [x (walk/postwalk #(if (seq? %) (vec %) %) x)]
      (pr-str (if (some symbol? (tree-seq coll? seq x)) (list 'quote x) x)))))

(defn cases
  "Returns tests, up to 100, with the values the reference forms give for made inputs. An
  input that gives an error or takes too long is no test. Throws if the reference fails a
  test of the spec, or gives no value."
  [forms spec extra-tests]
  (let [source (str/join "\n" (map pr-str forms))
        wrong (first (remove :ok (validate/run-tests source (:tests (env/extract spec extra-tests)))))
        _ (when wrong
            (fail (str "the reference fails " (:test wrong) ": " (:detail wrong))))
        calls (inputs spec extra-tests)
        details (each-alone forms (mapcat tree/read-all calls) "(= :cljjev/none (cljjev-body))")
        found (for [[call detail] (map vector calls details)
                    :let [[_ got] (re-find #"^FAIL expected :cljjev/none, got (.+)$" detail)
                          want (some-> got wanted)]
                    :when want]
                (str "(= " want " " call ")"))]
    (when (empty? found)
      (fail "the reference gives no value for any input made from the tests"))
    (vec (take max-cases found))))

(defn mismatch
  "Returns the result of one of cases that code fails, or nil if it passes them all. solved
  holds the library entries that code may call.
  ponytail: only the first few failures are run again without the step limit; a program that
  hits the limit on more inputs than that, and is right on those few, passes."
  [cases solved code]
  (let [details (each-alone (concat (map :tree solved) (tree/read-all code))
                            (mapcat tree/read-all cases)
                            "(cljjev-body)")
        failed (->> (map vector cases details)
                    (remove #(= "PASS" (second %)))
                    ;; a wrong value is sure; an error may be only the step limit
                    (sort-by #(if (= "FAIL" (second %)) 0 1))
                    (take confirmed)
                    (map first))
        source (str (str/join (map :source solved)) (g/source {:code code}))]
    (->> failed
         (mapv #(future (first (validate/run-tests source [%]))))
         (mapv deref)
         (remove :ok)
         first)))

(defn- update-best [outcome f & args]
  (let [at (.indexOf ^java.util.List (:attempts outcome) (g/best outcome))]
    (apply update-in outcome [:attempts at] f args)))

(defn solve
  "Calls search, a function of extra tests that returns an outcome, with a few of cases. A
  program that passes and then differs from the reference gives one more test and one more
  search, three searches at most. Returns the last outcome: with :agreed, the number of
  cases, or with the case its best program fails among that program's results. log sees each
  failed case."
  [search cases solved log]
  (loop [tests (vec (take shown cases))
         left searches]
    (let [outcome (search tests)]
      (if-not (g/passed? outcome)
        outcome
        (let [{:keys [code from]} (g/best outcome)
              bad (mismatch cases solved code)]
          (cond
            (nil? bad)
            (assoc outcome :agreed (count cases))

            ;; shrink cut what the few tests did not need
            (and from (nil? (mismatch cases solved from)))
            (-> outcome
                (update-best assoc :code from)
                (assoc :agreed (count cases)))

            :else
            (do (log bad)
                (if (or (= left 1) (:stopped outcome))
                  (update-best outcome update :results conj bad)
                  (recur (conj tests (:test bad)) (dec left))))))))))
