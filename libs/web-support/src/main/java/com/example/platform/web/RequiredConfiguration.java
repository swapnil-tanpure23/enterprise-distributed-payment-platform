package com.example.platform.web;

import java.util.TreeSet;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.env.OriginTrackedMapPropertySource;
import org.springframework.core.env.ConfigurableEnvironment;

/**
 * Stops a service whose configuration refers to a variable that is not set. Spring would otherwise
 * use the reference itself as the value, and a password would be the text <code>${NAME}</code>,
 * which anyone can read in the configuration file.
 */
class RequiredConfiguration implements BeanFactoryPostProcessor {

  private final ConfigurableEnvironment environment;

  RequiredConfiguration(ConfigurableEnvironment environment) {
    this.environment = environment;
  }

  @Override
  public void postProcessBeanFactory(ConfigurableListableBeanFactory beans) {
    var missing = new TreeSet<String>();
    for (var source : environment.getPropertySources()) {
      if (source instanceof OriginTrackedMapPropertySource file) {
        for (String name : file.getPropertyNames()) {
          if (!isSet(name)) {
            missing.add(name);
          }
        }
      }
    }
    if (!missing.isEmpty()) {
      throw new IllegalStateException("Not configured, set their variables: " + missing);
    }
  }

  private boolean isSet(String name) {
    try {
      environment.getProperty(name); // Stricter than binding: it fails on an unknown variable.
      return true;
    } catch (IllegalArgumentException e) { // Its message quotes the value, so it is not passed on.
      return false;
    }
  }
}
