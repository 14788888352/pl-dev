    private void resolveAccountInfoReturns1() {
        if (methodAccountInfoReturns1 != null) return;
        if (settingGroupAccountInfoClass == null) return;
        try {
            FindMethod fm = new FindMethod();
            MethodMatcher mm = new MethodMatcher();
            mm.declaredClass(settingGroupAccountInfoClass.getName());
            mm.usingNumbers(1);
            mm.returnType("int");
            fm.matcher(mm);
            List<MethodData> results = activeBridge().findMethod(fm);
            for (MethodData md : results) {
                methodAccountInfoReturns1 = KavaReflector.findMethod(
                        KavaReflector.loadClass(md.getClassName(), classLoader), md.getName());
                logDetail("AccountInfo.returns1: " + md.getName());
                break;
            }
        } catch (Throwable e) {
            HLog.e(TAG + " AccountInfo.returns1 失败: " + e.getMessage(), e);
        }
    }
