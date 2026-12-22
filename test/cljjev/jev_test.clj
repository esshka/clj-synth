(ns cljjev.jev-test
  (:require [clojure.test :refer :all]
            [cljjev.jev :as jev])
  (:import (com.sun.net.httpserver HttpHandler HttpServer)
           (java.net InetAddress InetSocketAddress)))

(set! *warn-on-reflection* true)

(def ^:private check-answers #'jev/check-answers)

(def ^:private questions
  {"prod" {:type "choice" :criteria {"a" "..." "b" "..."}}
   "fit0" {:type "score" :criteria ["Wrong" "Right"]}})

(deftest well-formed-answers-pass
  (let [answers {"prod" {"choice" "a" "probabilities" {"a" 0.8 "b" 0.2}}
                 "fit0" {"score" 2}}]
    (is (= answers (check-answers questions answers)))))

(deftest malformed-answers-fail-fast-and-name-the-field
  (are [message answers]
       (jev/jev-error? (is (thrown-with-msg? clojure.lang.ExceptionInfo message
                                             (check-answers questions answers))))
    #"no answer to fit0"
    {"prod" {"choice" "a" "probabilities" {"a" 1.0}}}

    #"answer to fit0, field \"score\""
    {"prod" {"choice" "a" "probabilities" {"a" 1.0}} "fit0" {}}

    #"answer to prod, field \"probabilities\""
    {"prod" {"choice" "a"} "fit0" {"score" 1}}))

(deftest an-answer-that-is-not-json-is-a-jev-error
  (let [server (HttpServer/create (InetSocketAddress. (InetAddress/getLoopbackAddress) 0) 0)
        body (.getBytes "<html>gateway</html>")]
    (.createContext server "/" (reify HttpHandler
                                 (handle [_ exchange]
                                   (.sendResponseHeaders exchange 200 (count body))
                                   (with-open [out (.getResponseBody exchange)]
                                     (.write out body)))))
    (.start server)
    (try
      (let [ask (jev/client "key" :url (str "http://127.0.0.1:" (.getPort (.getAddress server)) "/"))]
        (is (jev/jev-error? (is (thrown-with-msg? clojure.lang.ExceptionInfo #"not JSON: <html>"
                                                  (ask {} questions))))))
      (finally
        (.stop server 0)))))
