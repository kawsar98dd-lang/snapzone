package com.nativeautoposter.pro.nativeengine
fun main(){
 fun t(name:String, expected:Boolean, action:ProjectLogoutEvidence.()->Unit){val evidence=ProjectLogoutEvidence();evidence.action();check(evidence.confirmed()==expected);println("PASS $name")}
 t("complete logout",true){request();acknowledge(true);loggingOut();closed()}
 t("ordinary close",false){closed()}
 t("ambiguous acknowledgement",false){request();loggingOut();closed()}
 t("no provider transition",false){request();acknowledge(true);closed()}
 t("invalidated",false){request();acknowledge(true);loggingOut();invalidate();closed()}
 t("provider error",false){request();acknowledge(false);loggingOut();closed()}
}
