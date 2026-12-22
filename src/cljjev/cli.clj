(ns cljjev.cli
  "Command line: clojure -M:run [--mock] [--trace] [--test FORM]... SPEC..."
  (:require [clojure.java.io :as jio]
            [clojure.string :as str]
            [clojure.tools.cli :as cli]
            [cljjev.env :as env]
            [cljjev.generate :as g]
            [cljjev.jev :as jev]
            [cljjev.library :as library]
            [cljjev.like :as like]
            [cljjev.oracle :as oracle]
            [cljjev.policy :as policy]
            [cljjev.wording :as wording]))

(set! *warn-on-reflection* true)

(defn- dotenv
  "Returns the KEY=VALUE lines of the file at path as a map, {} if there is no file."
  ([] (dotenv ".env"))
  ([path]
   (let [f (jio/file path)]
     (if-not (.isFile f)
       {}
       (into {} (for [ln (str/split-lines (slurp f))
                      :when (and (str/includes? ln "=")
                                 (not (str/starts-with? (str/triml ln) "#")))
                      :let [[k v] (str/split ln #"=" 2)]]
                  [(str/trim k) (-> v str/trim (str/replace #"^['\"]+|['\"]+$" ""))]))))))

(defn api-key
  "Returns TYPESAFE_API_KEY or JEV_API_KEY: from the environment, else from ./.env."
  []
  (let [env (into (dotenv) (System/getenv))]
    (some not-empty [(env "TYPESAFE_API_KEY") (env "JEV_API_KEY")])))

(def ^:private cli-options
  (let [limit (fn [flag doc k]
                [nil flag doc :default (get g/default-limits k) :parse-fn parse-long
                 :validate [#(and % (pos? %)) "must be a whole number above 0"]])]
    [[nil "--test FORM" "extra test form for the last SPEC, e.g. '(= 120 (factorial 5))'"
      :multi true :default [] :update-fn conj]
     [nil "--mock" "use the local mock policy, not the API"]
     [nil "--trace" "print every Choice to stderr"]
     [nil "--pick" "let Jev pick each repair among concrete changes (experimental)"]
     [nil "--sure" "ask Jev what the function returns for more inputs; its sure answers are tests"]
     [nil "--like FILE" "Clojure file with a known version of the function; the program must agree with it"]
     [nil "--plan" "ask Jev if a formula or a repetition gives the result; word the first step to match"]
     [nil "--model MODEL" "Jev model" :default "jev-latest"]
     (limit "--max-depth N" "deepest nesting for compound forms" :max-depth)
     (limit "--max-steps N" "decisions per program" :max-steps)
     (limit "--tries N" "programs to build and test" :tries)
     [nil "--out FILE" "also write the program to this file"]
     ["-h" "--help"]]))

(def ^:private usage-error
  "cljjev: expected a SPEC argument; (= ...) forms inside it become tests")

(defn- err [& xs]
  (binding [*out* *err*]
    (apply println xs)))

(defn- log-decision [d]
  (err (format "  %-18s → %-16s p=%.2f of %d" (get-in d [:hole :hint]) (:choice d)
               (double (get (:probs d) (:choice d) 1.0)) (max 1 (count (:probs d))))))

(defn- log-attempt [a]
  (err (str "-- program " (if (:edit a) (str "edit " (:edit a)) "#1") ": "
            (if (:results a) (str (g/score a) "/" (count (:results a)) " tests") "no tests"))))

(defn- policy [options]
  (let [key (when-not (:mock options) (api-key))]
    (cond
      key (jev/client key :model (:model options))
      (:mock options) (policy/mock-policy)
      :else (do (err "no TYPESAFE_API_KEY / JEV_API_KEY: using the mock policy")
                (policy/mock-policy)))))

(defn- report
  "Prints the best program to stdout and its test results to stderr; a later program of
  the run goes after the earlier ones in out-file. Returns the exit code, 2 when Jev failed
  before a program passed."
  [outcome out-file later?]
  (let [best (g/best outcome)
        text (if later? (str (:code best) "\n") (g/source best))]
    (println text)
    (when out-file
      (spit out-file (str (when later? "\n") text) :append later?))
    (if (nil? (:results best))
      (do (err "tests: none run (no tests, or no bb/clojure on PATH)")
          0)
      (do (doseq [r (:results best)]
            (err (str (if (:ok r) "PASS" "FAIL") "  " (:test r) "  " (if (:ok r) "" (:detail r)))))
          (err (str "programs: " (count (:attempts outcome)) ", API calls: " (:calls outcome)))
          (cond (g/passed? outcome) 0 (:stopped outcome) 2 :else 1)))))

(defn run
  "Runs the command line args. Returns the exit code: 0 pass (or no tests run), 1 tests
  fail, 2 error."
  [args]
  (let [{:keys [options arguments errors summary]} (cli/parse-opts args cli-options)]
    (cond
      (:help options)
      (do (println "usage: cljjev [options] SPEC...\n" summary)
          0)

      (or errors (empty? arguments))
      (do (err (str/join "\n" (or errors [usage-error])))
          2)

      :else
      (try
        ;; each spec that passes is an option for the specs after it
        (let [calls (atom 0)
              reference (some-> (:like options) like/read-reference)
              _ (when (and reference (not-any? #(like/defines? reference %) arguments))
                  (throw (ex-info (str (:like options) " does not define the function of any SPEC")
                                  {:type :cljjev.env/spec})))
              ask (policy options)
              policy (fn [state questions]
                       (swap! calls inc)
                       (ask state questions))]
          (loop [[spec & more] arguments
                 solved []
                 code 0]
            (let [before @calls
                  extra (if more [] (:test options))
                  cases (when (and reference (like/defines? reference spec))
                          (like/cases reference spec extra))
                  ;; the reference knows the values, so Jev is not asked for them
                  sure (and (:sure options) (not cases))
                  asked (if sure (oracle/sure-tests spec policy) [])
                  _ (when (seq asked) (err (str "tests from Jev: " (str/join " " asked))))
                  questions (if (:plan options) (wording/questions spec policy solved) {})
                  search (fn [tests]
                           (library/solve spec policy solved
                                          :questions questions
                                          :tests (into (into asked extra) tests)
                                          :limits (merge g/default-limits
                                                         (select-keys options [:max-depth :max-steps :tries]))
                                          :log (if (:trace options) log-decision (fn [_]))
                                          :log-attempt log-attempt
                                          :flow (if (:pick options) :pick :score)))
                  solve #(if cases
                           (like/solve search cases solved
                                       (fn [bad]
                                         (err (str "differs from the reference: " (:test bad) "  " (:detail bad)))))
                           (search []))
                  outcome (solve)
                  ;; without this part the later specs lose an option, so it gets one more search
                  outcome (if (and more (not (g/passed? outcome)) (not (:stopped outcome)))
                            (do (err "cljjev: no program passed; searching once more")
                                (solve))
                            outcome)
                  outcome (oracle/second-look outcome spec asked policy)
                  _ (doseq [t (:dropped outcome)]
                      (err (str "dropped Jev's test " t " after a second look")))
                  outcome (if sure
                            (oracle/shrink-look outcome spec policy (apply str (map :source solved))
                                                (oracle/calls spec))
                            outcome)
                  _ (when (:agreed outcome)
                      (err (str "agrees with the reference on " (:agreed outcome) " inputs")))
                  _ (when (:uncut outcome)
                      (err "undid the shrink: Jev backs the program before the cut"))
                  _ (when (:stopped outcome)
                      (err (str "cljjev: Jev failed, so this is the best program so far: "
                                (:stopped outcome))))
                  ;; every question for this spec, not only those of the last search
                  outcome (assoc outcome :calls (- @calls before))
                  code (max code (long (report outcome (:out options) (not= spec (first arguments)))))]
              (if more
                (recur more
                       (cond-> solved
                         (g/passed? outcome) (conj (library/entry spec (g/best outcome))))
                       code)
                code))))
        (catch clojure.lang.ExceptionInfo e
          (if (or (g/generation-error? e) (jev/jev-error? e) (env/spec-error? e))
            (do (err (str "cljjev: " (ex-message e)))
                2)
            (throw e)))))))

(defn -main
  "Runs the command line args and exits with the code of run."
  [& args]
  (System/exit (run args)))
