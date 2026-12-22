(ns cljjev.plan
  "Plans: the decisions of a program with changes applied, as a map of path to decision
  that build replays. A change is [decision-index alternative]."
  (:require [clojure.string :as str]
            [cljjev.catalog :as catalog]))

(def swap-alt "swap")
(def wrap-prefix "wrap:")
(def restart-prefix "restart:")

(defn within?
  "Returns true if path is root or lies below it."
  [path root]
  (and (>= (count path) (count root))
       (= (subvec path 0 (count root)) root)))

(defn- mirror
  "Returns decision d moved between the two argument subtrees of the form at root; it
  takes the other slot."
  [root slots d]
  (or (first (for [[src dst] [[(conj root 1) (conj root 2)] [(conj root 2) (conj root 1)]]
                   :when (within? (:path d) src)]
               (assoc d
                      :path (into dst (subvec (:path d) (count src)))
                      :hole (if (= (:path d) src) (get slots dst) (:hole d)))))
      d))

(defn- wrapped
  "Returns decision d moved one level down, into argument a of (op a b) at root."
  [op root d]
  (assoc d
         :path (into (conj root 1) (subvec (:path d) (count root)))
         :hole (if (= (:path d) root) (first (catalog/arg-holes op)) (:hole d))))

(defn- apply-edit
  "Returns plan, a map of path to decision, with decision d switched to alt, its
  arguments swapped, or wrapped."
  [plan d alt]
  (let [path (:path d)
        inside (for [[p x] plan :when (and (within? p path) (not= p path))] x)
        outside (into {} (remove #(within? (key %) path) plan))
        [moved own] (cond
                      (= alt swap-alt)
                      (let [slots (into {} (for [x inside
                                                 :when (#{(conj path 1) (conj path 2)} (:path x))]
                                             [(:path x) (:hole x)]))]
                        [(map #(mirror path slots %) inside) d])

                      (str/starts-with? alt wrap-prefix)
                      (let [op (subs alt (count wrap-prefix))]
                        [(map #(wrapped op path %) (cons d inside)) (assoc d :choice op)])

                      ;; the old subtree goes; Jev rebuilds it
                      :else [[] (assoc d :choice alt)])]
    (into (assoc outside path own) (map (juxt :path identity)) moved)))

(defn make-plan
  "Returns the decisions of parent with every change [index alt] applied, as a map of
  path to decision. The changes touch disjoint subtrees. A restart keeps only the
  decisions before it, so every later hole is asked again."
  [parent changes]
  (let [decisions (:decisions parent)
        [[i alt]] changes]
    (if (str/starts-with? alt restart-prefix)
      (let [d (nth decisions i)]
        (-> (into {} (map (juxt :path identity)) (take i decisions))
            (assoc (:path d) (assoc d :choice (subs alt (count restart-prefix))))))
      (reduce (fn [plan [i alt]] (apply-edit plan (nth decisions i) alt))
              (into {} (map (juxt :path identity)) decisions)
              changes))))

(defn describe
  "Returns changes to parent as text for the log."
  [parent changes]
  (str/join " + " (for [[i alt] changes
                        :let [d (nth (:decisions parent) i)]]
                    (str "`" (get-in d [:hole :hint]) "`: "
                         (cond
                           (= alt swap-alt) (str "swap arguments of " (:choice d))
                           (str/starts-with? alt wrap-prefix)
                           (str "wrap " (:choice d) " in (" (subs alt (count wrap-prefix)) " ...)")
                           (str/starts-with? alt restart-prefix)
                           (str "restart " (:choice d) " -> " (subs alt (count restart-prefix)))
                           :else (str (:choice d) " -> " alt))))))
