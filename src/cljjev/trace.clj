(ns cljjev.trace
  "Runs a program with spies around chosen subtrees, and reports what each one evaluated
  to on one test."
  (:require [clojure.string :as str]
            [clojure.walk :as walk]
            [cljjev.tree :as tree]
            [cljjev.validate :as validate]))

(def ^:private spy-mark "@@spy")

(def ^:private prelude
  (walk/postwalk-replace
   {'KEEP 3} ; first values kept per subtree; the last one is kept too
   '[(def cljjev-trace (atom {}))
     (def cljjev-steps (atom 0))
     (defn cljjev-spy [k v]
       (when (> (swap! cljjev-steps inc) 100000) (throw (ex-info "trace limit" {})))
       (swap! cljjev-trace update k
              (fn [{:keys [n head]}]
                {:n (inc (or n 0))
                 :head (if (< (count head) KEEP) ((fnil conj []) head v) head)
                 :final v}))
       v)]))

;; a recursion's base case runs last, so the last value is kept, not only the first
(def ^:private report
  (walk/postwalk-replace
   {'MARK spy-mark 'KEEP 3 'WIDTH 60} ; characters kept per value
   '(doseq [[k {:keys [n head final]}] @cljjev-trace
            s (concat (map pr-str head)
                      (when (> n (inc KEEP)) [(str "... " (- n KEEP 1) " more")])
                      (when (> n KEEP) [(pr-str final)]))]
      (println MARK k (subs s 0 (min WIDTH (count s)))))))

(defn has-recur?
  "Returns true if node is, or holds, a recur form."
  [node]
  (or (= (tree/head node) "recur") (and (tree/branch? node) (boolean (some has-recur? node)))))

(defn instrument
  "Returns node with the subtree at each path in spots (a map of path to key) wrapped
  as (cljjev-spy key subtree)."
  ([node spots] (instrument node spots []))
  ([node spots path]
   (let [node (if (tree/branch? node)
                (tree/with-items node (map-indexed (fn [i c] (instrument c spots (conj path i))) node))
                node)]
     (if-let [k (get spots path)]
       (list 'cljjev-spy k node)
       node))))

(defn trace-values
  "Runs test against code, with its spies. Returns {key [value-text ...]} for the spies
  that ran; {} when the run times out."
  ([code test] (trace-values code test (validate/runtime) 4))
  ([code test command timeout]
   (let [forms (concat ['(ns generated.core)] prelude (tree/read-all code)
                       [(list 'try (first (tree/read-all test)) '(catch Throwable e nil)) report])
         done (when command (validate/run-script command (str/join "\n" (map pr-str forms)) timeout))
         prefix (str spy-mark " ")]
     (reduce (fn [acc line]
               (let [[k v] (str/split (subs line (count prefix)) #" " 2)]
                 (update acc k (fnil conj []) v)))
             {}
             (filter #(str/starts-with? % prefix) (some-> done :out str/split-lines))))))
